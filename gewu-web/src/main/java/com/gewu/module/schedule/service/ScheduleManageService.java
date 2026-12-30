package com.gewu.module.schedule.service;

import com.gewu.common.BizException;
import com.gewu.module.agent.dispatch.TaskRuntimeService;
import com.gewu.module.schedule.dto.ScheduleRequest;
import com.gewu.module.schedule.entity.ScheduleEntity;
import com.gewu.module.schedule.mapper.ScheduleMapper;
import com.gewu.module.workflow.service.WorkflowDefinitionRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 调度管理服务（V2.11.0 R2 T2.1/T2.3）：schedule 表 CRUD + 触发历史查询。
 *
 * <p>新增/启停时即时重算 next_run_at；禁用时置空 next_run_at（重启用再算）。
 * 触发历史走 {@link TaskRuntimeService#listByParentSession}（parent_session_id=
 * 'schedule:{id}' 关联约定，见 ScheduleExecutionService）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScheduleManageService {

    private final ScheduleMapper scheduleMapper;
    private final ScheduleExecutionService executionService;
    private final WorkflowDefinitionRegistry definitionRegistry;
    private final TaskRuntimeService taskRuntimeService;
    private final com.gewu.module.billing.service.TenantResolverService tenantResolverService;

    /** 全量调度列表 */
    public List<ScheduleEntity> list() {
        return scheduleMapper.selectList(null);
    }

    /**
     * 新增调度：校验（时间二选一/cron 可解析/payloadType 合法/工作流存在）后落库，
     * 并按当前时间预计算 next_run_at。
     */
    public ScheduleEntity create(ScheduleRequest req, String creatorId) {
        String payloadType = req.getPayloadType() == null ? ScheduleExecutionService.TYPE_WORKFLOW_RUN
                : req.getPayloadType();
        validateRequest(req, payloadType);

        ScheduleEntity row = new ScheduleEntity();
        row.setName(req.getName().trim());
        row.setCron(req.getCron() == null || req.getCron().isBlank() ? null : req.getCron().trim());
        row.setIntervalSeconds(req.getIntervalSeconds());
        row.setPayloadType(payloadType);
        row.setPayloadRef(req.getPayloadRef().trim());
        row.setEnabled(req.getEnabled() == null || req.getEnabled() ? 1 : 0);
        row.setCreatorId(creatorId);
        // V3.0.0 R5/T5.1：调度挂租户——请求上下文优先，兜底按创建者归属回查
        row.setTenantId(resolveTenantId(creatorId));
        row.setUpdateTime(LocalDateTime.now());
        if (row.getEnabled() == 1) {
            row.setNextRunAt(ScheduleService.computeNextRun(
                    row.getCron(), row.getIntervalSeconds(), LocalDateTime.now()));
        }
        scheduleMapper.insert(row);
        log.info("[Schedule] 新增调度：id={}, name={}, payloadType={}, payloadRef={}",
                row.getId(), row.getName(), row.getPayloadType(), row.getPayloadRef());
        return row;
    }

    /**
     * 更新调度（PUT /{id}）：支持启停与字段修正；启用态重算 next_run_at，禁用态置空。
     */
    public ScheduleEntity update(Long id, ScheduleRequest req) {
        ScheduleEntity row = scheduleMapper.selectById(id);
        if (row == null) {
            throw new BizException(404, "调度不存在: " + id);
        }
        String payloadType = req.getPayloadType() != null ? req.getPayloadType() : row.getPayloadType();
        // 合并后整体校验（时间字段二选一以合并结果为准）
        String cron = req.getCron() != null ? req.getCron() : row.getCron();
        Long interval = req.getIntervalSeconds() != null ? req.getIntervalSeconds() : row.getIntervalSeconds();
        ScheduleService.validate(cron, interval);

        if (req.getName() != null && !req.getName().isBlank()) {
            row.setName(req.getName().trim());
        }
        row.setCron(cron == null || cron.isBlank() ? null : cron.trim());
        row.setIntervalSeconds(interval);
        row.setPayloadType(payloadType);
        if (req.getPayloadRef() != null && !req.getPayloadRef().isBlank()) {
            row.setPayloadRef(req.getPayloadRef().trim());
        }
        if (ScheduleExecutionService.TYPE_WORKFLOW_RUN.equals(payloadType)) {
            requireWorkflowExists(row.getPayloadRef());
        }
        // V2.12.0 R5/T5.1：agent_message 载荷结构校验（agent/message JSON，message 必填）
        if (ScheduleExecutionService.TYPE_AGENT_MESSAGE.equals(payloadType)) {
            try {
                ScheduleExecutionService.parseAgentMessagePayload(row.getPayloadRef());
            } catch (IllegalArgumentException e) {
                throw new BizException(400, "agent_message 载荷非法：" + e.getMessage());
            }
        }
        boolean enabled = req.getEnabled() != null ? req.getEnabled() : row.getEnabled() == 1;
        row.setEnabled(enabled ? 1 : 0);
        row.setNextRunAt(enabled
                ? ScheduleService.computeNextRun(row.getCron(), row.getIntervalSeconds(), LocalDateTime.now())
                : null);
        row.setUpdateTime(LocalDateTime.now());
        scheduleMapper.updateById(row);
        log.info("[Schedule] 更新调度：id={}, name={}, enabled={}", row.getId(), row.getName(), row.getEnabled());
        return row;
    }

    /**
     * 触发历史（T2.3）：该调度最近的 task_runtime 执行留档（含状态/耗时/失败原因）。
     */
    public List<com.gewu.module.agent.entity.TaskRuntimeEntity> listRuns(Long id, int limit) {
        ScheduleEntity row = scheduleMapper.selectById(id);
        if (row == null) {
            throw new BizException(404, "调度不存在: " + id);
        }
        return taskRuntimeService.listByParentSession(
                ScheduleExecutionService.scheduleOrigin(id), limit);
    }

    // ==================== 校验 ====================

    private void validateRequest(ScheduleRequest req, String payloadType) {
        if (req.getName() == null || req.getName().isBlank()) {
            throw new BizException(400, "调度名称不能为空");
        }
        if (req.getPayloadRef() == null || req.getPayloadRef().isBlank()) {
            throw new BizException(400, "payloadRef 不能为空");
        }
        ScheduleService.validate(req.getCron(), req.getIntervalSeconds());
        if (!ScheduleExecutionService.TYPE_WORKFLOW_RUN.equals(payloadType)
                && !ScheduleExecutionService.TYPE_AGENT_MESSAGE.equals(payloadType)) {
            throw new BizException(400, "payloadType 仅支持 workflow_run | agent_message: " + payloadType);
        }
        if (ScheduleExecutionService.TYPE_WORKFLOW_RUN.equals(payloadType)) {
            requireWorkflowExists(req.getPayloadRef().trim());
        }
        // V2.12.0 R5/T5.1：agent_message 载荷结构校验（agent/message JSON，message 必填）
        if (ScheduleExecutionService.TYPE_AGENT_MESSAGE.equals(payloadType)) {
            try {
                ScheduleExecutionService.parseAgentMessagePayload(req.getPayloadRef().trim());
            } catch (IllegalArgumentException e) {
                throw new BizException(400, "agent_message 载荷非法：" + e.getMessage());
            }
        }
    }

    private void requireWorkflowExists(String workflowId) {
        if (definitionRegistry.get(workflowId) == null) {
            throw new BizException(400, "工作流定义不存在: " + workflowId);
        }
    }

    /** V3.0.0 R5/T5.1：调度归属租户——请求上下文优先（租户内创建），否则按创建者归属回查 */
    private Long resolveTenantId(String creatorId) {
        Long ctx = com.gewu.infrastructure.tenant.TenantContext.get();
        if (ctx != null && ctx > 0) {
            return ctx;
        }
        return creatorId != null ? tenantResolverService.tenantOfUsername(creatorId)
                : com.gewu.module.billing.service.TenantResolverService.DEFAULT_TENANT_ID;
    }
}
