package com.gewu.module.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.gewu.common.BizException;
import com.gewu.module.agent.entity.AgentMessageInbox;
import com.gewu.module.agent.entity.BotTrigger;
import com.gewu.module.agent.mapper.AgentMessageInboxMapper;
import com.gewu.module.agent.mapper.BotTriggerMapper;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.billing.service.TenantBillingService;
import com.gewu.module.billing.service.TenantResolverService;
import com.gewu.module.schedule.service.ScheduleService;
import com.gewu.infrastructure.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 自主 Bot 执行服务（V3.0.0 R10/TR2）。
 *
 * <p>触发面统一收口：schedule 型复用既有调度行（R5 租户上下文/余额预检全生效），
 * manual 型走 {@link #invoke}；event 型由 AgentEventBus 派发（TR1）。
 * 执行 = 组装任务文本（prompt_template + 未读收件箱注入）→ {@code AsyncTaskDispatcher}
 * 异步派发（R5/T5.2 租户快照传递、R9 授权闸门、R5.4 工具配额全链路生效）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BotExecutionService {

    /** 收件箱消息注入的模板头 */
    static final String INBOX_HEADER = "[收件箱消息]";

    private final BotTriggerMapper triggerMapper;
    private final AgentMessageInboxMapper inboxMapper;
    private final com.gewu.module.agent.registry.AgentRegistry agentRegistry;
    private final com.gewu.module.agent.dispatch.AsyncTaskDispatcher asyncTaskDispatcher;
    private final com.gewu.module.user.mapper.UserMapper userMapper;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private final TenantBillingService billingService;
    private final TenantResolverService tenantResolverService;
    private final AuditService auditService;

    /**
     * 触发一个 Bot 执行回合（手动/事件共用入口；schedule 型由调度行经 AgentMessagePayload 已覆盖）。
     *
     * @param botId      agent_definition.id（role='bot'）
     * @param source     触发来源描述（manual:{username} / event:{type}）
     * @param taskText   本次任务文本（模板渲染后；可空——空则仅消费收件箱）
     * @return runId（异步派发受理号；受理失败返回 null 并留档）
     */
    public String invoke(String botId, String source, String taskText) {
        var def = agentRegistry.get(botId);
        if (def == null || def.getConfig() == null || !"bot".equals(def.getConfig().getRole())) {
            throw new BizException(404, "Bot 不存在: " + botId);
        }
        if (!Boolean.TRUE.equals(def.getEnabled())) {
            throw new BizException(400, "Bot 已停用: " + botId);
        }
        // R5/T5.1：Bot 归属租户上下文（Bot 由租户管理员创建，definition.tenant_id 即租户）
        Long tenantId = agentRegistry.tenantOf(botId);
        tenantId = (tenantId != null && tenantId > 0) ? tenantId : TenantResolverService.DEFAULT_TENANT_ID;
        TenantContext.set(tenantId);
        try {
            // R1/T1.3：余额预检（不足直接拒绝受理）
            billingService.precheck(tenantId);
            String message = composeTaskText(botId, taskText);
            if (message == null || message.isBlank()) {
                log.info("[Bot] 无任务文本且收件箱为空，跳过本轮触发：bot={}, source={}", botId, source);
                return null;
            }
            // R10/TR2：Bot 主体身份（sys_user.user_type='bot'，username=bot:{botId}）——消耗归属/审计按主体落库
            Long botUserId = resolveOrCreateBotPrincipal(botId);
            com.gewu.module.agent.dispatch.DispatchContext ctx = com.gewu.module.agent.dispatch.DispatchContext.builder()
                    .parentUserId(botUserId)
                    .callerAgentId(null)
                    // 无人值守：审批类工具走网关自动跳过并留档（与调度触发链路同语义）
                    .unattended(true)
                    .build();
            String runId = asyncTaskDispatcher.submit(
                    com.gewu.module.agent.dispatch.TaskRuntimeService.TYPE_SUBAGENT, botId, message, ctx);
            if (runId != null) {
                auditService.record("agent.bot_triggered", "agent", botId,
                        Map.of("source", String.valueOf(source), "runId", runId,
                                "inboxCount", String.valueOf(drainCount(botId))), true);
            }
            return runId;
        } finally {
            TenantContext.clear();
        }
    }

    /** 任务文本 = prompt 模板 + 未读收件箱注入（消费即标记 consumed） */
    String composeTaskText(String botId, String taskText) {
        List<AgentMessageInbox> unread = inboxMapper.selectList(new LambdaQueryWrapper<AgentMessageInbox>()
                .eq(AgentMessageInbox::getToAgentId, botId)
                .eq(AgentMessageInbox::getStatus, "unread")
                .orderByAsc(AgentMessageInbox::getId));
        StringBuilder sb = new StringBuilder();
        if (taskText != null && !taskText.isBlank()) {
            sb.append(taskText.trim());
        }
        for (AgentMessageInbox msg : unread) {
            sb.append(sb.length() > 0 ? "\n" : "").append(INBOX_HEADER)
                    .append("（").append(msg.getFromSource()).append("）").append(msg.getContent());
        }
        if (unread.isEmpty() && (taskText == null || taskText.isBlank())) {
            return null;
        }
        // 标记消费（runId 由调用方回填；此处先置 consumed，失败旁路不阻断——消息已注入任务文本）
        inboxMapper.update(null, new LambdaUpdateWrapper<AgentMessageInbox>()
                .eq(AgentMessageInbox::getToAgentId, botId)
                .eq(AgentMessageInbox::getStatus, "unread")
                .set(AgentMessageInbox::getStatus, "consumed"));
        return sb.toString();
    }

    private int drainCount(String botId) {
        return inboxMapper.selectCount(new LambdaQueryWrapper<AgentMessageInbox>()
                .eq(AgentMessageInbox::getToAgentId, botId)
                .eq(AgentMessageInbox::getStatus, "unread")).intValue();
    }

    /** 投递收件箱消息（TR3 发送面：用户 @提及 / send_agent_message 工具 / 事件） */
    public Long deliver(String toAgentId, String fromSource, String content, String sessionId) {
        AgentMessageInbox msg = new AgentMessageInbox();
        msg.setToAgentId(toAgentId);
        msg.setFromSource(fromSource);
        msg.setContent(content);
        msg.setSessionId(sessionId);
        msg.setStatus("unread");
        Long tenantId = TenantContext.getOrDefault();
        msg.setTenantId(tenantId > 0 ? tenantId : TenantResolverService.DEFAULT_TENANT_ID);
        msg.setCreateTime(LocalDateTime.now());
        inboxMapper.insert(msg);
        // TR2：收件为 Bot 且 trigger 配置了 inbox.message 事件 → 事件触发消费（M2 事件总线的落地最小闭环）
        tryTriggerOnInbox(toAgentId, msg.getTenantId(), source(msg));
        return msg.getId();
    }

    private String source(AgentMessageInbox msg) {
        return "inbox:" + msg.getFromSource();
    }

    /** inbox.message 事件触发：有配 event=inbox.message 触发器的 Bot 收到消息即触发消费 */
    private void tryTriggerOnInbox(String botId, Long tenantId, String source) {
        try {
            var def = agentRegistry.get(botId);
            if (def == null || def.getConfig() == null || !"bot".equals(def.getConfig().getRole())) {
                return; // 普通 agent 的收件箱由下次被触发时消费/@提及唤起
            }
            Long prev = TenantContext.get();
            TenantContext.set(tenantId);
            try {
                invoke(botId, "event:inbox.message", null);
            } finally {
                if (prev == null) {
                    TenantContext.clear();
                } else {
                    TenantContext.set(prev);
                }
            }
        } catch (Exception e) {
            log.warn("[Bot] inbox.message 事件触发失败（消息保留已消费，下轮触发可再注入需人工核查）：bot={}, err={}",
                    botId, e.getMessage());
        }
    }

    /** 更新触发器最后执行时间（调度面回调；事件面同步使用） */
    public void markTriggerRun(Long triggerId) {
        if (triggerId == null) {
            return;
        }
        triggerMapper.update(null, new LambdaUpdateWrapper<BotTrigger>()
                .eq(BotTrigger::getId, triggerId)
                .set(BotTrigger::getLastRunAt, LocalDateTime.now()));
    }

    /**
     * Bot 主体用户（R10/TR2：身份并入用户体系）——username=bot:{botId}，user_type='bot'，
     * 禁登录（status=0 + 随机口令）；首建后复用。查询/创建异常时回退 null（派发不带主体）。
     */
    private Long resolveOrCreateBotPrincipal(String botId) {
        String username = "bot:" + botId;
        try {
            var existing = userMapper.selectOne(new LambdaQueryWrapper<com.gewu.module.user.entity.User>()
                    .eq(com.gewu.module.user.entity.User::getUsername, username).last("LIMIT 1"));
            if (existing != null) {
                return existing.getId();
            }
            var u = new com.gewu.module.user.entity.User();
            u.setUsername(username);
            u.setEmail(username + "@bot.internal");
            u.setPassword(passwordEncoder.encode(java.util.UUID.randomUUID().toString()));
            u.setNickname("Bot " + botId);
            u.setStatus(0); // 禁登录：仅作执行主体
            u.setUserType("bot");
            u.setCreateTime(LocalDateTime.now());
            u.setUpdateTime(LocalDateTime.now());
            userMapper.insert(u);
            log.info("[Bot] 主体用户已创建：username={}, userId={}", username, u.getId());
            return u.getId();
        } catch (Exception e) {
            log.warn("[Bot] 主体用户解析失败（回退无主体派发）：bot={}, err={}", botId, e.getMessage());
            return null;
        }
    }
}
