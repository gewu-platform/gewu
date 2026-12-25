package com.gewu.module.schedule.service;

import com.gewu.common.BizException;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.schedule.dto.ScheduleRequest;
import com.gewu.module.schedule.entity.ScheduleEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SC2 调度任务升格（V2.23.0，对标 OpenClaw job promotion）。
 *
 * <p>语义：管理员从触发历史（task_runtime 留档）确认某类重复手动/临时执行有价值常态化，
 * 一键升格为定时调度。不做「自动 promotion」——意外建档风险大于便利（PLAN 取舍记录）。</p>
 *
 * <p>升格来源两类：手动触发的 workflow run / agent message（origin 非 schedule: 前缀的留档行），
 * 以及对话中重复出现的同类请求（由管理员在 UI 勾选，本服务只做创建动作与审计）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SchedulePromotionService {

    private final ScheduleManageService manageService;
    private final AuditService auditService;

    /**
     * 从触发历史升格：把一次成功的手动/临时执行固化为定时调度。
     *
     * @param req       调度定义（payloadType/payloadRef 与源执行对齐，cron/interval 二选一）
     * @param sourceRun 源触发留档 runId（审计追溯）
     * @param actor     操作者
     * @param request   审计上下文
     */
    public ScheduleEntity promote(ScheduleRequest req, String sourceRun, String actor,
                                  jakarta.servlet.http.HttpServletRequest request) {
        ScheduleEntity created;
        try {
            created = manageService.create(req, actor);
        } catch (IllegalArgumentException e) {
            throw new BizException(400, e.getMessage());
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("name", created.getName());
        detail.put("payloadType", created.getPayloadType());
        detail.put("payloadRef", created.getPayloadRef());
        detail.put("promotedFromRun", sourceRun == null ? "" : sourceRun);
        detail.put("origin", "promotion");
        auditService.record(request, "schedule.promote", "schedule",
                String.valueOf(created.getId()), detail, true);
        log.info("[SC2] 调度升格完成：schedule={}, fromRun={}, actor={}",
                created.getId(), sourceRun, actor);
        return created;
    }
}
