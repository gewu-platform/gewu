package com.gewu.module.agent.service;

import com.gewu.common.BizException;
import com.gewu.module.agent.definition.AgentConfig;
import com.gewu.module.agent.definition.AgentDefinition;
import com.gewu.module.agent.entity.AgentMessageInbox;
import com.gewu.module.agent.mapper.AgentMessageInboxMapper;
import com.gewu.module.agent.registry.AgentRegistry;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.billing.service.TenantBillingService;
import com.gewu.module.billing.service.TenantResolverService;
import com.gewu.infrastructure.tenant.TenantContext;
import com.gewu.module.user.mapper.UserMapper;
import com.gewu.module.agent.mapper.BotTriggerMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V3.0.0 R10/TR2：Bot 执行服务单测——收件箱注入/租户上下文/派发受理/非 Bot 拒绝。
 */
class BotExecutionServiceTest {

    @BeforeAll
    static void initTableInfo() {
        // LambdaQueryWrapper 依赖 MP TableInfo 缓存，纯单测需手工初始化（对齐 ScheduleServiceTest）
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                AgentMessageInbox.class);
    }

    private BotTriggerMapper triggerMapper;
    private AgentMessageInboxMapper inboxMapper;
    private AgentRegistry agentRegistry;
    private com.gewu.module.agent.dispatch.AsyncTaskDispatcher dispatcher;
    private UserMapper userMapper;
    private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private TenantBillingService billingService;
    private TenantResolverService tenantResolverService;
    private AuditService auditService;
    private BotExecutionService service;

    @BeforeEach
    void setUp() {
        triggerMapper = mock(BotTriggerMapper.class);
        inboxMapper = mock(AgentMessageInboxMapper.class);
        agentRegistry = mock(AgentRegistry.class);
        dispatcher = mock(com.gewu.module.agent.dispatch.AsyncTaskDispatcher.class);
        userMapper = mock(UserMapper.class);
        passwordEncoder = mock(org.springframework.security.crypto.password.PasswordEncoder.class);
        billingService = mock(TenantBillingService.class);
        tenantResolverService = mock(TenantResolverService.class);
        auditService = mock(AuditService.class);
        service = new BotExecutionService(triggerMapper, inboxMapper, agentRegistry, dispatcher,
                userMapper, passwordEncoder, billingService, tenantResolverService, auditService);
        when(agentRegistry.tenantOf(anyString())).thenReturn(1L);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private AgentDefinition botDef(String role, boolean enabled) {
        return AgentDefinition.builder()
                .id("bot-1").name("Bot").enabled(enabled)
                .config(AgentConfig.builder().role(role).build())
                .build();
    }

    @Test
    void 非bot定义_拒绝() {
        when(agentRegistry.get("bot-1")).thenReturn(botDef("master", true));
        assertThatThrownBy(() -> service.invoke("bot-1", "manual:admin", "任务"))
                .isInstanceOf(BizException.class);
        verify(dispatcher, never()).submit(anyString(), anyString(), anyString(), any());
    }

    @Test
    void 停用bot_拒绝() {
        when(agentRegistry.get("bot-1")).thenReturn(botDef("bot", false));
        assertThatThrownBy(() -> service.invoke("bot-1", "manual:admin", "任务"))
                .isInstanceOf(BizException.class);
    }

    @Test
    void 正常触发_派发并审计() {
        when(agentRegistry.get("bot-1")).thenReturn(botDef("bot", true));
        when(inboxMapper.selectList(any())).thenReturn(List.of());
        when(dispatcher.submit(anyString(), anyString(), anyString(), any())).thenReturn("run-1");

        String runId = service.invoke("bot-1", "manual:admin", "巡检任务");

        assertThat(runId).isEqualTo("run-1");
        verify(dispatcher).submit(eq("subagent"), eq("bot-1"), anyString(), any());
        verify(billingService).precheck(1L);
        verify(auditService).record(eq("agent.bot_triggered"), eq("agent"), eq("bot-1"),
                any(), eq(true));
        assertThat(TenantContext.isSet()).isFalse(); // finally 清理
    }

    @Test
    void 空任务空收件箱_跳过不派发() {
        when(agentRegistry.get("bot-1")).thenReturn(botDef("bot", true));
        when(inboxMapper.selectList(any())).thenReturn(List.of());

        String runId = service.invoke("bot-1", "manual:admin", null);

        assertThat(runId).isNull();
        verify(dispatcher, never()).submit(anyString(), anyString(), anyString(), any());
    }

    @Test
    void 收件箱未读注入并标记消费() {
        when(agentRegistry.get("bot-1")).thenReturn(botDef("bot", true));
        AgentMessageInbox msg = new AgentMessageInbox();
        msg.setToAgentId("bot-1");
        msg.setFromSource("user:admin");
        msg.setContent("处理一下昨天的报表");
        msg.setStatus("unread");
        when(inboxMapper.selectList(any())).thenReturn(List.of(msg));
        when(dispatcher.submit(anyString(), anyString(), anyString(), any())).thenReturn("run-2");

        service.invoke("bot-1", "manual:admin", null);

        // 消费标记 update 被调用
        verify(inboxMapper).update(eq(null), any());
        // 派发任务文本包含注入消息
        org.mockito.ArgumentCaptor<String> taskCap = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(dispatcher).submit(eq("subagent"), eq("bot-1"), taskCap.capture(), any());
        assertThat(taskCap.getValue()).contains(BotExecutionService.INBOX_HEADER);
        assertThat(taskCap.getValue()).contains("处理一下昨天的报表");
    }

    @Test
    void deliver_落库带租户与来源() {
        TenantContext.set(2L);
        when(inboxMapper.insert(any(AgentMessageInbox.class))).thenReturn(1);
        // inbox.message 事件触发：agentRegistry 查无 bot 定义（普通 agent 收件）→ 不触发执行
        when(agentRegistry.get("agent-x")).thenReturn(botDef("normal", true));

        Long id = service.deliver("agent-x", "user:admin", "你好", null);

        // mock insert 不回填主键：断言不抛异常即可；落库字段用 captor 校验
        org.mockito.ArgumentCaptor<AgentMessageInbox> cap =
                org.mockito.ArgumentCaptor.forClass(AgentMessageInbox.class);
        verify(inboxMapper).insert(cap.capture());
        assertThat(cap.getValue().getTenantId()).isEqualTo(2L);
        assertThat(cap.getValue().getStatus()).isEqualTo("unread");
        verify(dispatcher, never()).submit(anyString(), anyString(), anyString(), any());
    }
}
