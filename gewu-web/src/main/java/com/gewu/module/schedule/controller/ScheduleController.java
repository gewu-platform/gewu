package com.gewu.module.schedule.controller;

import com.gewu.common.BizException;
import com.gewu.common.R;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.schedule.dto.ScheduleRequest;
import com.gewu.module.schedule.entity.ScheduleEntity;
import com.gewu.module.schedule.service.ScheduleManageService;
import com.gewu.module.schedule.service.SchedulePromotionService;
import com.gewu.module.schedule.service.ScheduleReconciliationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 定时调度 REST API（V2.11.0 R2 T2.1/T2.3，/api/schedules，ADMIN 权限）。
 *
 * <p>端点：列表 / 新增 / 更新（含启停）/ 最近触发历史。
 * 安全约束由 SecurityConfig 的 {@code /api/schedules/** → hasRole(ADMIN)} 强制（服务端权限，前端仅展示）。</p>
 */
@Slf4j
@PreAuthorize("hasAuthority('schedules:manage')")
@RestController
@RequestMapping("/api/schedules")
@RequiredArgsConstructor
public class ScheduleController {

    private final ScheduleManageService manageService;
    private final AuditService auditService;
    private final ScheduleReconciliationService reconciliationService;
    private final SchedulePromotionService promotionService;

    /** 调度列表 */
    @GetMapping
    public R<List<ScheduleEntity>> list() {
        return R.success(manageService.list());
    }

    /** 新增调度（校验失败 400；workflow_run 载荷引用不存在的工作流定义 400） */
    @PostMapping
    public R<ScheduleEntity> create(@RequestBody ScheduleRequest req, Authentication authentication,
                                    jakarta.servlet.http.HttpServletRequest request) {
        ScheduleEntity created;
        try {
            created = manageService.create(req, actor(authentication));
        } catch (IllegalArgumentException e) {
            throw new BizException(400, e.getMessage());
        }
        auditService.record(request, "schedule.create", "schedule",
                String.valueOf(created.getId()),
                java.util.Map.of("name", created.getName(), "payloadType", created.getPayloadType()), true);
        return R.success(created);
    }

    /** 更新调度（含启停；启用态重算 next_run_at，禁用态置空） */
    @PutMapping("/{id}")
    public R<ScheduleEntity> update(@PathVariable Long id, @RequestBody ScheduleRequest req,
                                    jakarta.servlet.http.HttpServletRequest request) {
        ScheduleEntity updated;
        try {
            updated = manageService.update(id, req);
        } catch (IllegalArgumentException e) {
            throw new BizException(400, e.getMessage());
        }
        auditService.record(request, "schedule.update", "schedule", String.valueOf(id),
                java.util.Map.of("name", updated.getName(), "enabled", updated.getEnabled()), true);
        return R.success(updated);
    }

    /** 最近触发历史（task_runtime 留档，含状态/耗时/失败原因；默认 20 条） */
    @GetMapping("/{id}/runs")
    public R<List<?>> runs(@PathVariable Long id,
                           @RequestParam(defaultValue = "20") int limit) {
        return R.success(manageService.listRuns(id, limit));
    }

    /** V2.23.0 SC1：单调度对账（连续失败/触发缺失漂移发现，只告警不自动重跑） */
    @GetMapping("/{id}/reconcile")
    public R<String> reconcile(@PathVariable Long id) {
        return R.success(reconciliationService.reconcile(id));
    }

    /** V2.23.0 SC2：调度升格（从触发历史固化为定时调度；promotedFromRun 审计追溯） */
    @PostMapping("/promote")
    public R<ScheduleEntity> promote(@RequestBody ScheduleRequest req,
                                     @RequestParam(required = false) String sourceRun,
                                     Authentication authentication,
                                     jakarta.servlet.http.HttpServletRequest request) {
        return R.success(promotionService.promote(req, sourceRun, actor(authentication), request));
    }

    private static String actor(Authentication authentication) {
        return authentication == null ? "system" : authentication.getName();
    }
}
