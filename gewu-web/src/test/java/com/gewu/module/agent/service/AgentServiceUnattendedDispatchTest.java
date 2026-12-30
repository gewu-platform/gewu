package com.gewu.module.agent.service;

import com.gewu.client.LangChain4jConfig;
import com.gewu.module.agent.definition.AgentConfig;
import com.gewu.module.agent.definition.AgentDefinition;
import com.gewu.module.agent.dispatch.DispatchContext;
import com.gewu.module.agent.dispatch.SubAgentLifecyclePublisher;
import com.gewu.module.agent.registry.AgentRegistry;
import com.gewu.module.agent.sandbox.SandboxPathGuard;
import com.gewu.module.agent.skill.SkillLibraryService;
import com.gewu.module.agent.support.AgentKnowledgeScopeResolver;
import com.gewu.module.agent.tools.ToolRegistry;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.chat.service.ChatMessageService;
import com.gewu.module.chat.service.ChatSessionService;
import com.gewu.module.chat.service.ContextCompactService;
import com.gewu.module.chat.service.TokenUsageService;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.memory.service.MemoryService;
import com.gewu.module.monitor.service.LlmMonitorService;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.12.0 R5/T5.2：AgentService 无人值守派发链路测试（mock ChatModel，不依赖真实 LLM）。
 *
 * <p>覆盖：调度触发（unattended=true）下审批类工具（search）自动跳过并留档
 * （audit agent.unattended_tool_skipped，工具不执行，循环继续至产出终答）；
 * 手动派发（unattended 非 true）保持既有免审批语义（requireApproval=FALSE 工具照常执行）。</p>
 */
class AgentServiceUnattendedDispatchTest {

    private ToolRegistry toolRegistry;
    private AgentRegistry agentRegistry;
    private AuditService auditService;
    private LangChain4jConfig langChain4jConfig;
    private ChatModel chatModel;
    private AgentService service;

    @BeforeEach
    void setUp() {
        toolRegistry = mock(ToolRegistry.class);
        agentRegistry = mock(AgentRegistry.class);
        auditService = mock(AuditService.class);
        langChain4jConfig = mock(LangChain4jConfig.class);
        chatModel = mock(ChatModel.class);
        when(langChain4jConfig.getChatModel(anyString())).thenReturn(chatModel);
        when(langChain4jConfig.getActiveModel()).thenReturn("test-model");
        when(toolRegistry.getDescription("search")).thenReturn("外部检索");
        when(agentRegistry.isToolAllowed(any(AgentDefinition.class), anyString())).thenReturn(true);

        service = new AgentService(
                toolRegistry, agentRegistry,
                mock(com.gewu.module.agent.service.AgentGrantService.class),
                mock(com.gewu.module.user.mapper.UserMapper.class),
                langChain4jConfig, mock(LlmMonitorService.class),
                mock(com.gewu.module.agent.service.ModelFailoverService.class),
                mock(com.gewu.module.setting.service.LlmProviderService.class),
                mock(ChatMessageService.class), mock(ChatSessionService.class), mock(TokenUsageService.class),
                mock(com.gewu.module.billing.service.TenantBillingService.class),
                mock(KnowledgeBaseService.class), mock(ContextCompactService.class), mock(MemoryService.class),
                mock(SubAgentLifecyclePublisher.class), mock(AgentKnowledgeScopeResolver.class),
                new SandboxPathGuard(), auditService, mock(AgentExecutionService.class),
                mock(SkillLibraryService.class),
                mock(com.gewu.infrastructure.pii.PiiRedactionService.class),
                mock(com.gewu.module.chat.service.ConversationService.class),
                mock(com.gewu.infrastructure.storage.FileStorage.class),
                new com.gewu.module.agent.steering.SteeringChannel(),
                mock(com.gewu.module.knowledge.service.QueryExpansionService.class));
        // init() 构造审批协调器（restorePending 走 mock executionService，默认返回 0）
        service.init();
    }

    private void defineWorker() {
        when(agentRegistry.get("worker-a")).thenReturn(AgentDefinition.builder()
                .id("worker-a").name("W").enabled(true)
                .systemPrompt("worker")
                .config(AgentConfig.builder().build())
                .build());
        when(agentRegistry.getToolSpecifications("worker-a")).thenReturn(List.of());
    }

    /** 第一轮模型请求返回 search 工具调用，第二轮返回纯文本终答 */
    private void modelCallsSearchThenAnswer() {
        ToolExecutionRequest searchReq = ToolExecutionRequest.builder()
                .id("tc-1").name("search").arguments("{}").build();
        AiMessage withTool = AiMessage.builder()
                .text("需要检索")
                .toolExecutionRequests(List.of(searchReq))
                .build();
        when(chatModel.chat(any(ChatRequest.class))).thenReturn(
                ChatResponse.builder().aiMessage(withTool).build(),
                ChatResponse.builder().aiMessage(AiMessage.from("最终回答")).build());
    }

    private DispatchContext ctx(Boolean unattended) {
        return DispatchContext.builder()
                .parentUserId(7L).parentSessionId("schedule:5")
                .callerAgentId("worker-a")
                .unattended(unattended)
                .build();
    }

    @Test
    void 无人值守派发_审批类工具自动跳过并留档_不挂死产出终答() {
        defineWorker();
        modelCallsSearchThenAnswer();

        com.gewu.module.agent.dispatch.SubAgentResult result = service.runSubAgent("worker-a", "巡检任务", ctx(true), "run-1");

        assertThat(result).isNotNull();
        assertThat(result.finalAnswer()).isEqualTo("最终回答");
        // 工具从未真正执行
        verify(toolRegistry, never()).execute(any());
        // 跳过原因留档（audit）
        verify(auditService).record(eq("agent.unattended_tool_skipped"), eq("schedule"),
                anyString(), any(), eq(false));
        // 审批类工具未产生挂起审批项
        assertThat(service.getPendingApprovals()).isEmpty();
        // 跳过后循环继续：模型被再次调用直至终答
        verify(chatModel, times(2)).chat(any(ChatRequest.class));
    }

    @Test
    void 手动派发免审批语义零改变_工具照常执行() {
        defineWorker();
        modelCallsSearchThenAnswer();
        when(toolRegistry.execute(any())).thenReturn("检索结果");

        com.gewu.module.agent.dispatch.SubAgentResult result = service.runSubAgent("worker-a", "任务", ctx(null), "run-2");

        assertThat(result.finalAnswer()).isEqualTo("最终回答");
        // 手动派发（unattended≠true）：requireApproval=FALSE → 工具照常执行，无无人值守留档
        verify(toolRegistry).execute(any());
        verify(auditService, never()).record(eq("agent.unattended_tool_skipped"), anyString(),
                anyString(), any(), eq(false));
        // 第一轮工具结果回填后第二轮产出终答
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatModel, times(2)).chat(captor.capture());
        List<ChatMessage> secondRoundMessages = captor.getAllValues().get(1).messages();
        assertThat(secondRoundMessages.stream().anyMatch(m -> m.toString().contains("检索结果"))).isTrue();
    }
}
