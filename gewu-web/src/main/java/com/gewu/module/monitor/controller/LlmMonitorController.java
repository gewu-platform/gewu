package com.gewu.module.monitor.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.gewu.common.R;
import com.gewu.module.monitor.dto.CallLogQuery;
import com.gewu.module.monitor.dto.ModelUsageView;
import com.gewu.module.monitor.dto.MonitorStatsView;
import com.gewu.module.monitor.dto.UsageReportView;
import com.gewu.module.monitor.entity.LlmCallLog;
import com.gewu.module.monitor.service.LlmMonitorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * LLM 调用监控面板 REST API
 *
 * 端点：/api/monitor/stats、/api/monitor/logs、/api/monitor/models
 * 认证：SecurityConfig anyRequest().authenticated() 已覆盖，无需单独放行。
 * P0/sec-07 权限矩阵：全平台统计/排行/跨用户报表仅 ADMIN；
 * 调用日志 ADMIN 全量可见，普通用户强制过滤为自己的记录（userId 请求字段不受信任，服务端覆盖）。
 */
@Slf4j
@RestController
@RequestMapping("/api/monitor")
@RequiredArgsConstructor
public class LlmMonitorController {

    private final LlmMonitorService llmMonitorService;
    private final com.gewu.module.monitor.service.UsageReportService usageReportService;
    /** P0/sec-07：权限矩阵与当前用户解析 */
    private final com.gewu.module.monitor.service.UsageQuotaService usageQuotaService;

    /**
     * 获取监控统计（今日）。P0/sec-07：全平台聚合数据仅 ADMIN
     */
    @GetMapping("/stats")
    public R<MonitorStatsView> getStats() {
        requireAdmin();
        return R.success(llmMonitorService.getStats());
    }

    /**
     * 分页查询调用日志。P0/sec-07：ADMIN 全量；普通用户强制 userId=自己（防横向读取他人 PII）
     */
    /**
     * 只读查询入口（GET）：租户视角代访仅放行 GET（TenantContextFilter 对写方法 403），
     * POST /logs 在代访下不可用，本端点为同一查询逻辑的读方法形态（V3.0.0 租户视角实证修复）。
     * 参数经 Spring query-string 绑定 CallLogQuery（page/size/startDate 等均有 setter）。
     */
    @GetMapping("/logs")
    public R<Map<String, Object>> queryLogsGet(CallLogQuery query) {
        return queryLogs(query);
    }

    @PostMapping("/logs")
    public R<Map<String, Object>> queryLogs(@RequestBody CallLogQuery query) {
        if (!usageQuotaService.isCurrentUserAdmin()) {
            Long currentUserId = usageQuotaService.resolveCurrentUserId();
            // P0/sec-07：解析不到用户身份时拒绝（不能退化为全量查询）
            if (currentUserId == null) {
                throw new com.gewu.common.BizException(403, "无法解析当前用户身份，拒绝查询调用日志");
            }
            query.setUserId(currentUserId);
        }
        Page<LlmCallLog> page = llmMonitorService.queryLogs(query);
        Map<String, Object> result = new HashMap<>();
        result.put("records", page.getRecords());
        result.put("total", page.getTotal());
        result.put("page", page.getCurrent());
        result.put("size", page.getSize());
        return R.success(result);
    }

    /**
     * 模型使用排行（今日）。P0/sec-07：全平台聚合数据仅 ADMIN
     */
    @GetMapping("/models")
    public R<List<ModelUsageView>> getModelRanking() {
        requireAdmin();
        return R.success(llmMonitorService.getModelRanking());
    }

    /**
     * T6 用量报表：view=day|user|agent，days 近 N 天（默认 7，上限 90）。
     * P0/sec-07：view=user（跨用户聚合）与 view=agent（跨 Agent 聚合）仅 ADMIN。
     */
    @GetMapping("/usage/report")
    public R<java.util.List<UsageReportView>> usageReport(
            @RequestParam(defaultValue = "day") String view,
            @RequestParam(required = false) Integer days) {
        boolean admin = usageQuotaService.isCurrentUserAdmin();
        // P0/sec-07：view=user（跨用户聚合）与 view=agent（跨 Agent 聚合）仅 ADMIN
        if (!"day".equals(view)) {
            requireAdmin();
        }
        // V2.22.0 TC1 数据面修复：view=day 原为全平台聚合且对普通用户开放——非 ADMIN 强制本人口径
        if (!admin) {
            Long userId = usageQuotaService.resolveCurrentUserId();
            if (userId == null) {
                throw new com.gewu.common.BizException(403, "未登录或无法识别用户");
            }
            return R.success(usageReportService.selfUsage(userId, days));
        }
        return R.success(usageReportService.report(view, days));
    }

    /**
     * V2.22.0 TC1：个人中心本人口径用量（按日 + 当日配额快照）。
     * 服务端强制 userId=自己（sec-07 同款），无跨用户聚合。
     */
    @GetMapping("/usage/self")
    public R<java.util.Map<String, Object>> usageSelf(
            @RequestParam(defaultValue = "30") Integer days) {
        Long userId = usageQuotaService.resolveCurrentUserId();
        if (userId == null) {
            throw new com.gewu.common.BizException(403, "未登录或无法识别用户");
        }
        java.util.Map<String, Object> data = new java.util.HashMap<>();
        data.put("days", usageReportService.selfUsage(userId, days));
        data.put("quota", usageQuotaService.quotaSnapshot(userId));
        return R.success(data);
    }

    /** P0/sec-07：非 ADMIN 抛 403 */
    private void requireAdmin() {
        if (!usageQuotaService.isCurrentUserAdmin()) {
            throw new com.gewu.common.BizException(403, "监控统计与跨用户报表需要管理员权限");
        }
    }
}
