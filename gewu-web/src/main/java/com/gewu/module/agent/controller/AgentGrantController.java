package com.gewu.module.agent.controller;

import com.gewu.common.R;
import com.gewu.module.agent.entity.AgentGrant;
import com.gewu.module.agent.service.AgentGrantGate;
import com.gewu.module.agent.service.AgentGrantService;
import com.gewu.module.monitor.service.UsageQuotaService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Agent 授权治理端点（V3.0.0 R9 T9.1~T9.3）。
 *
 * <p>成员：申请、查我的授权状态；管理员（tenant admin / platform ADMIN）：审批队列、通过/拒绝/回收。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/grants")
@RequiredArgsConstructor
public class AgentGrantController {

    private final AgentGrantService grantService;
    private final UsageQuotaService usageQuotaService;

    private String username() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null ? auth.getName() : null;
    }

    /** 成员：我被某个 Agent 的授权状态（GRANTED/PENDING/NONE） */
    @GetMapping("/state/{agentId}")
    public R<Map<String, Object>> myState(@PathVariable String agentId) {
        var st = grantService.stateOf(agentId, username(), usageQuotaService.isCurrentUserAdmin());
        return R.success(Map.of("agentId", agentId, "state", st.name()));
    }

    /** 成员：申请受限 Agent 的使用授权 */
    @PostMapping("/request/{agentId}")
    public R<AgentGrant> request(@PathVariable String agentId, @RequestBody(required = false) Map<String, String> body) {
        String note = body != null ? body.get("note") : null;
        return R.success(grantService.request(agentId, username(), note, grantService.currentTenantId()));
    }

    /** 管理员：待审批清单 */
    @GetMapping("/pending")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'agent:grants:manage')")
    public R<List<AgentGrant>> pending() {
        return R.success(grantService.pendingList(grantService.currentTenantId()));
    }

    /** 管理员：某 Agent 的授权全表（租户管理员仅本租户授权行） */
    @GetMapping("/agent/{agentId}")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'agent:grants:manage')")
    public R<List<AgentGrant>> byAgent(@PathVariable String agentId) {
        return R.success(grantService.byAgent(agentId,
                grantService.isPlatformAdmin(username())));
    }

    /** 管理员：审批通过（租户管理员仅本租户授权行） */
    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'agent:grants:manage')")
    public R<AgentGrant> approve(@PathVariable Long id) {
        grantService.assertManageable(id, username());
        return R.success(grantService.approve(id, username()));
    }

    /** 管理员：拒绝（reason 落库；租户管理员仅本租户授权行） */
    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'agent:grants:manage')")
    public R<AgentGrant> reject(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body) {
        grantService.assertManageable(id, username());
        String reason = body != null ? body.get("reason") : null;
        return R.success(grantService.reject(id, username(), reason));
    }

    /** 管理员：回收（立即生效——判定查库；租户管理员仅本租户授权行） */
    @PostMapping("/{id}/revoke")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'agent:grants:manage')")
    public R<Void> revoke(@PathVariable Long id) {
        grantService.assertManageable(id, username());
        grantService.revoke(id, username());
        return R.success(null);
    }
}
