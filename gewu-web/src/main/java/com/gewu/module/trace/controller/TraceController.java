package com.gewu.module.trace.controller;

import com.gewu.common.R;
import com.gewu.module.trace.TraceService;
import com.gewu.module.trace.TraceView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

/**
 * V2.12.0 R2/T2.2：整体回放查询端点（ADMIN）。
 *
 * <p>端点：GET /api/trace/{runId}——按轮次 runId 聚合 token_usage + llm_call_log 返回 JSON 链路。
 * 认证：SecurityConfig {@code /api/trace/**} hasRole("ADMIN")（管理面运维端点，对齐 /api/evals/**）。</p>
 */
@Slf4j
@PreAuthorize("hasAuthority('trace:view')")
@RestController
@RequestMapping("/api/trace")
@RequiredArgsConstructor
public class TraceController {

    private final TraceService traceService;

    /**
     * 整体回放：按 runId 聚合单次执行链路
     */
    @GetMapping("/{runId}")
    public R<TraceView> replay(@PathVariable String runId) {
        if (runId == null || runId.isBlank()) {
            return R.error(400, "runId 不能为空");
        }
        return R.success(traceService.replay(runId));
    }
}
