package com.gewu.module.agent.service;

import com.gewu.client.LangChain4jConfig;
import com.gewu.module.chat.service.ChatMessageService;
import com.gewu.module.agent.definition.AgentConfig;
import com.gewu.module.agent.definition.AgentDefinition;
import com.gewu.module.agent.dispatch.SubAgentLifecyclePublisher;
import com.gewu.module.agent.registry.AgentRegistry;
import com.gewu.module.agent.sandbox.SandboxPathGuard;
import com.gewu.module.agent.skill.SkillLibraryService;
import com.gewu.module.agent.support.AgentKnowledgeScopeResolver;
import com.gewu.module.agent.tools.ToolRegistry;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.chat.service.ChatSessionService;
import com.gewu.module.chat.service.ContextCompactService;
import com.gewu.module.chat.service.TokenUsageService;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.memory.service.MemoryService;
import com.gewu.module.monitor.service.LlmMonitorService;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R3/T3.1+T3.2：AgentService 执行前复核——白名单外工具与路径违规
 * 均「记审计 + 拒绝执行」，工具执行器不得被调用。
 */
class AgentServicePolicyGuardTest {

    private ToolRegistry toolRegistry;
    private AgentRegistry agentRegistry;
    private AuditService auditService;
    private AgentService service;
    private Method executeWithDispatch;

    @BeforeEach
    void setUp() throws Exception {
        toolRegistry = mock(ToolRegistry.class);
        agentRegistry = mock(AgentRegistry.class);
        auditService = mock(AuditService.class);
        service = new AgentService(
                toolRegistry, agentRegistry,
                mock(com.gewu.module.agent.service.AgentGrantService.class),
                mock(com.gewu.module.user.mapper.UserMapper.class),
                mock(LangChain4jConfig.class), mock(LlmMonitorService.class),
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
        executeWithDispatch = AgentService.class.getDeclaredMethod(
                "executeWithDispatch", ToolExecutionRequest.class, String.class, String.class, Long.class);
        executeWithDispatch.setAccessible(true);
    }

    private ToolExecutionRequest req(String name, String args) {
        return ToolExecutionRequest.builder().id("tc-1").name(name).arguments(args).build();
    }

    private void define(AgentConfig config) {
        when(agentRegistry.get("a-1")).thenReturn(AgentDefinition.builder()
                .id("a-1").name("A").toolIds(List.of("read_file", "calculator")).config(config).build());
        when(agentRegistry.isToolAllowed(any(AgentDefinition.class), anyString())).thenAnswer(inv ->
                inv.getArgument(0) instanceof AgentDefinition d
                        && "read_file".equals(inv.getArgument(1))
                        && (d.getConfig() == null || d.getConfig().getAllowedTools() == null
                        || d.getConfig().getAllowedTools().contains("read_file")));
    }

    private String runGuard(ToolExecutionRequest request) throws Exception {
        return (String) executeWithDispatch.invoke(service, request, null, "a-1", 1L);
    }

    @Test
    void 白名单外工具_记审计并拒绝执行() throws Exception {
        define(AgentConfig.builder().allowedTools(List.of("calculator")).build());

        String out = runGuard(req("read_file", "{}"));

        assertThat(out).contains("权限拒绝");
        verify(auditService).record(eq("agent.tool_denied"), eq("agent"), eq("a-1"), any(), eq(false));
        verify(toolRegistry, never()).execute(any());
    }

    @Test
    void 路径命中黑名单_记审计并拒绝执行() throws Exception {
        define(AgentConfig.builder().sandboxPathDenylist(List.of("/etc/**")).build());

        String out = runGuard(req("read_file", "{\"path\":\"/etc/passwd\"}"));

        assertThat(out).contains("沙箱路径拒绝").contains("黑名单");
        verify(auditService).record(eq("agent.sandbox_path_denied"), eq("agent"), eq("a-1"), any(), eq(false));
        verify(toolRegistry, never()).execute(any());
    }

    @Test
    void 派发工具同样受白名单校验_未授权agent_dispatch不建派发上下文() throws Exception {
        define(AgentConfig.builder().allowedTools(List.of("calculator")).build());
        when(agentRegistry.isToolAllowed(any(AgentDefinition.class), eq("agent_dispatch")))
                .thenReturn(false);

        String out = runGuard(req("agent_dispatch",
                "{\"workerAgentId\":\"worker\",\"task\":\"x\"}"));

        assertThat(out).contains("权限拒绝");
        verify(auditService).record(eq("agent.tool_denied"), eq("agent"), eq("a-1"), any(), eq(false));
        verify(toolRegistry, never()).execute(any());
    }

    @Test
    void 无规则时_工具正常执行_默认行为不变() throws Exception {
        define(AgentConfig.builder().build());
        when(toolRegistry.execute(any())).thenReturn("ok");

        String out = runGuard(req("read_file", "{\"path\":\"/etc/passwd\"}"));

        assertThat(out).isEqualTo("ok");
        verify(auditService, never()).record(anyString(), anyString(), any(), any(), eq(false));
        verify(toolRegistry).execute(any());
    }
}
