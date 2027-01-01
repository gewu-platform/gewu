package com.gewu.module.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.module.agent.entity.BotTrigger;
import com.gewu.module.agent.mapper.BotTriggerMapper;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.schedule.entity.ScheduleEntity;
import com.gewu.module.schedule.mapper.ScheduleMapper;
import com.gewu.module.schedule.service.ScheduleExecutionService;
import com.gewu.infrastructure.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Bot 触发器管理（V3.0.0 R10/TR2 管理面）。
 *
 * <p>schedule 型触发器在创建时同步落一行 {@code schedule}（payloadType=agent_message、
 * payloadRef 指向 bot:{id} 协议）复用既有调度触发面——R5 租户上下文/余额预检/R6 CAS 抢占全生效；
 * event/manual 型仅登记，由 AgentEventBus/手动接口派发。删除触发器同步清理调度行。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BotTriggerService {

    /** Bot 调度载荷协议：payloadRef = {"agentId":"bot:{id}","message":"[bot-trigger:{triggerId}]"} */
    static final String BOT_SCHEDULE_MESSAGE_PREFIX = "[bot-trigger:";

    private final BotTriggerMapper triggerMapper;
    private final ScheduleMapper scheduleMapper;
    private final AuditService auditService;

    public List<BotTrigger> listByBot(String botId) {
        return triggerMapper.selectList(new LambdaQueryWrapper<BotTrigger>()
                .eq(BotTrigger::getBotId, botId)
                .orderByDesc(BotTrigger::getId));
    }

    @Transactional
    public BotTrigger create(BotTrigger req) {
        if (req.getBotId() == null || req.getBotId().isBlank()) {
            throw new BizException(400, "botId 不能为空");
        }
        String type = req.getTriggerType();
        if (!"schedule".equals(type) && !"event".equals(type) && !"manual".equals(type)) {
            throw new BizException(400, "triggerType 仅支持 schedule | event | manual");
        }
        if ("schedule".equals(type) && req.getCron() == null && req.getIntervalSeconds() == null) {
            throw new BizException(400, "schedule 型触发器需要 cron 或 intervalSeconds");
        }
        if ("event".equals(type) && (req.getEventType() == null || req.getEventType().isBlank())) {
            throw new BizException(400, "event 型触发器需要 eventType");
        }
        long tenantId = TenantContext.getOrDefault();
        req.setTenantId(tenantId > 0 ? tenantId : 1L);
        req.setEnabled((req.getEnabled() == null || req.getEnabled() == 1) ? 1 : 0);
        req.setCreateTime(LocalDateTime.now());
        req.setUpdateTime(LocalDateTime.now());
        triggerMapper.insert(req);
        if ("schedule".equals(type)) {
            Long scheduleId = createScheduleRow(req);
            req.setScheduleId(scheduleId);
            triggerMapper.updateById(req);
        }
        auditService.record("agent.bot_trigger_create", "agent", req.getBotId(),
                Map.of("triggerId", String.valueOf(req.getId()),
                        "type", String.valueOf(req.getTriggerType())), true);
        return req;
    }

    /** schedule 型触发器 → schedule 表行（复用触发面；R5.1 创建时挂租户） */
    private Long createScheduleRow(BotTrigger trigger) {
        ScheduleEntity row = new ScheduleEntity();
        row.setName("bot-trigger:" + trigger.getId() + ":" + trigger.getBotId());
        row.setCron(trigger.getCron());
        row.setIntervalSeconds(trigger.getIntervalSeconds());
        row.setPayloadType(ScheduleExecutionService.TYPE_AGENT_MESSAGE);
        row.setPayloadRef(botSchedulePayload(trigger));
        row.setEnabled(trigger.getEnabled());
        // V3.0.1 B4.5 修复：调度行必须落创建者（creator_id=username）——
        // executeAgentMessage 以创建者身份派发（resolveCreatorUserId）；缺省为 null 会导致
        // 到点触发恒失败（task_runtime failed「调度创建者不存在」），Bot 定时触发无法闭环。
        // 与 ScheduleController.create 的 actor(authentication) 同源。
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        row.setCreatorId(auth != null && auth.isAuthenticated() ? auth.getName() : null);
        // 调度行挂 Bot 归属租户（与触发器行同租户；agent_message 派发按此租户隔离）
        row.setTenantId(trigger.getTenantId());
        row.setUpdateTime(LocalDateTime.now());
        if (row.getEnabled() != null && row.getEnabled() == 1) {
            row.setNextRunAt(com.gewu.module.schedule.service.ScheduleService.computeNextRun(
                    row.getCron(), row.getIntervalSeconds(), LocalDateTime.now()));
        }
        scheduleMapper.insert(row);
        return row.getId();
    }

    static String botSchedulePayload(BotTrigger trigger) {
        String message = (trigger.getPromptTemplate() == null || trigger.getPromptTemplate().isBlank())
                ? BOT_SCHEDULE_MESSAGE_PREFIX + trigger.getId() + "] 定时触发"
                : BOT_SCHEDULE_MESSAGE_PREFIX + trigger.getId() + "] " + trigger.getPromptTemplate();
        // 调度载荷 agentId 必须是 agent_definition.id（Bot 定义本体）；消息头带触发器 id 供审计关联
        return com.gewu.module.schedule.service.ScheduleExecutionService
                .agentMessagePayload(trigger.getBotId(), message);
    }

    @Transactional
    public void delete(Long triggerId) {
        BotTrigger trigger = triggerMapper.selectById(triggerId);
        if (trigger == null) {
            return;
        }
        if (trigger.getScheduleId() != null) {
            scheduleMapper.deleteById(trigger.getScheduleId());
        }
        triggerMapper.deleteById(triggerId);
        auditService.record("agent.bot_trigger_delete", "agent", trigger.getBotId(),
                Map.of("triggerId", String.valueOf(triggerId)), true);
    }

    /** 启停（同步调度行） */
    @Transactional
    public BotTrigger setEnabled(Long triggerId, boolean enabled) {
        BotTrigger trigger = triggerMapper.selectById(triggerId);
        if (trigger == null) {
            throw new BizException(404, "触发器不存在: " + triggerId);
        }
        trigger.setEnabled(enabled ? 1 : 0);
        trigger.setUpdateTime(LocalDateTime.now());
        triggerMapper.updateById(trigger);
        if (trigger.getScheduleId() != null) {
            ScheduleEntity patch = new ScheduleEntity();
            patch.setId(trigger.getScheduleId());
            patch.setEnabled(enabled ? 1 : 0);
            if (enabled) {
                patch.setNextRunAt(com.gewu.module.schedule.service.ScheduleService.computeNextRun(
                        trigger.getCron(), trigger.getIntervalSeconds(), LocalDateTime.now()));
            }
            scheduleMapper.updateById(patch);
        }
        return trigger;
    }
}
