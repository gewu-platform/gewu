package com.gewu.module.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.module.agent.entity.AgentGrant;
import com.gewu.module.agent.mapper.AgentGrantMapper;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.billing.service.TenantResolverService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Agent 授权治理（V3.0.0 R9 T9.1~T9.3）：
 *
 * <p>受限 Agent（definition.requires_authorization=1）需要授权才可见/可执行。
 * 判定查库不信任缓存/JWT（T9.3）。USER 类型按 username 匹配；ROLE 类型按角色 code
 * （TENANT_ADMIN/USER）匹配；平台 ADMIN 恒可执行。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentGrantService {

    private final AgentGrantMapper grantMapper;
    private final TenantResolverService tenantResolverService;
    private final AuditService auditService;

    /**
     * T9.4 执行闸门：用户对 Agent 是否已授权（已授权/申请中/无记录）。
     * 返回 GRANTED / PENDING / NONE；调用方决定可见性与受理语义。
     * 判定查库（每次实时），不信任缓存/JWT。
     */
    public GrantState stateOf(String agentId, String username, boolean platformAdmin) {
        if (platformAdmin) {
            return GrantState.GRANTED;
        }
        List<AgentGrant> rows = grantMapper.selectList(new LambdaQueryWrapper<AgentGrant>()
                .eq(AgentGrant::getAgentId, agentId)
                .eq(AgentGrant::getSubjectType, "USER")
                .eq(AgentGrant::getSubjectId, username)
                .orderByDesc(AgentGrant::getId));
        for (AgentGrant r : rows) {
            if ("granted".equals(r.getStatus())) {
                return GrantState.GRANTED;
            }
            if ("pending".equals(r.getStatus())) {
                return GrantState.PENDING;
            }
        }
        // ROLE 型授权：用户带 TENANT_ADMIN 角色即通过 ROLE 授权（租户管理员全量可用）
        try {
            List<String> roles = tenantResolverService.rolesOf(username);
            if (roles.contains("TENANT_ADMIN")) {
                List<AgentGrant> roleRows = grantMapper.selectList(new LambdaQueryWrapper<AgentGrant>()
                        .eq(AgentGrant::getAgentId, agentId)
                        .eq(AgentGrant::getSubjectType, "ROLE")
                        .eq(AgentGrant::getSubjectId, "TENANT_ADMIN")
                        .eq(AgentGrant::getStatus, "granted"));
                if (!roleRows.isEmpty()) {
                    return GrantState.GRANTED;
                }
            }
        } catch (Exception e) {
            log.warn("[R9] ROLE 授权判定降级：agent={}, err={}", agentId, e.getMessage());
        }
        return GrantState.NONE;
    }

    public enum GrantState { GRANTED, PENDING, NONE }

    /** 当前租户（首版默认租户；R2 多租户展开后从上下文解析） */
    public long currentTenantId() {
        return com.gewu.infrastructure.tenant.TenantContext.get() != null
                ? com.gewu.infrastructure.tenant.TenantContext.get() : TenantBillingDefault.DEFAULT;
    }

    /** 默认租户常量内联（避免额外依赖） */
    private static final class TenantBillingDefault {
        static final long DEFAULT = 1L;
    }

    /** 成员申请（受限 Agent；重复 pending 幂等拒绝） */
    @Transactional
    public AgentGrant request(String agentId, String username, String requestNote, long tenantId) {
        GrantState st = stateOf(agentId, username, false);
        if (st == GrantState.GRANTED) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "已拥有该 Agent 的使用权");
        }
        if (st == GrantState.PENDING) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "已有待审批的申请，请等待管理员处理");
        }
        AgentGrant g = new AgentGrant();
        g.setAgentId(agentId);
        g.setTenantId(tenantId);
        g.setSubjectType("USER");
        g.setSubjectId(username);
        g.setStatus("pending");
        g.setRequestNote(requestNote);
        g.setRequester(username);
        g.setCreateTime(LocalDateTime.now());
        grantMapper.insert(g);
        auditService.record("agent.grant_request", "agent_grant", String.valueOf(g.getId()),
                java.util.Map.of("agentId", agentId, "username", username), true);
        return g;
    }

    /** 审批通过（租户管理员/平台 ADMIN） */
    @Transactional
    public AgentGrant approve(Long grantId, String approver) {
        AgentGrant g = grantMapper.selectById(grantId);
        if (g == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "授权记录不存在: " + grantId);
        }
        if (!"pending".equals(g.getStatus())) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "该申请不在待审批状态");
        }
        g.setStatus("granted");
        g.setApprover(approver);
        g.setGrantTime(LocalDateTime.now());
        grantMapper.updateById(g);
        auditService.record("agent.grant_approve", "agent_grant", String.valueOf(grantId),
                java.util.Map.of("agentId", g.getAgentId(), "subject", g.getSubjectId()), true);
        return g;
    }

    /** 拒绝（reason 落库） */
    @Transactional
    public AgentGrant reject(Long grantId, String approver, String reason) {
        AgentGrant g = grantMapper.selectById(grantId);
        if (g == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "授权记录不存在: " + grantId);
        }
        if (!"pending".equals(g.getStatus())) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "该申请不在待审批状态");
        }
        g.setStatus("revoked");
        g.setApprover(approver);
        g.setRejectReason(reason);
        g.setRevokeTime(LocalDateTime.now());
        grantMapper.updateById(g);
        auditService.record("agent.grant_reject", "agent_grant", String.valueOf(grantId),
                java.util.Map.of("agentId", g.getAgentId(), "reason", reason == null ? "" : reason), true);
        return g;
    }

    /** 回收（管理员，立即生效——判定查库无缓存） */
    @Transactional
    public void revoke(Long grantId, String approver) {
        AgentGrant g = grantMapper.selectById(grantId);
        if (g == null || !"granted".equals(g.getStatus())) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "仅已授权记录可回收");
        }
        g.setStatus("revoked");
        g.setApprover(approver);
        g.setRevokeTime(LocalDateTime.now());
        grantMapper.updateById(g);
        auditService.record("agent.grant_revoke", "agent_grant", String.valueOf(grantId),
                java.util.Map.of("agentId", g.getAgentId(), "subject", g.getSubjectId()), true);
    }

    /** 待审批清单（租户管理员审批队列） */
    public List<AgentGrant> pendingList(long tenantId) {
        return grantMapper.selectList(new LambdaQueryWrapper<AgentGrant>()
                .eq(AgentGrant::getTenantId, tenantId)
                .eq(AgentGrant::getStatus, "pending")
                .orderByDesc(AgentGrant::getCreateTime));
    }

    /** 某 Agent 的授权全表（管理视图）；非平台管理员仅本租户授权行（RBAC 分层） */
    public List<AgentGrant> byAgent(String agentId, boolean platformAdmin) {
        LambdaQueryWrapper<AgentGrant> qw = new LambdaQueryWrapper<AgentGrant>()
                .eq(AgentGrant::getAgentId, agentId)
                .orderByDesc(AgentGrant::getCreateTime);
        if (!platformAdmin) {
            qw.eq(AgentGrant::getTenantId, currentTenantId());
        }
        return grantMapper.selectList(qw);
    }

    /** V3.0.0 RBAC：审批操作租户校验——租户管理员仅可操作本租户授权行；平台管理员（ADMIN）不限 */
    public void assertManageable(Long grantId, String username) {
        AgentGrant g = grantMapper.selectById(grantId);
        if (g == null) {
            throw new IllegalArgumentException("授权记录不存在: " + grantId);
        }
        if (isPlatformAdmin(username)) {
            return;
        }
        long tid = currentTenantId();
        if (g.getTenantId() != null && g.getTenantId() != tid) {
            throw new com.gewu.common.BizException(403, "无权操作其他租户的授权记录");
        }
    }
    /** V3.0.0 R5：平台管理员判定（rolesOf 含 ADMIN；供子代理派发闸门跨层复用） */
    public boolean isPlatformAdmin(String username) {
        return username != null && tenantResolverService.rolesOf(username).contains("ADMIN");
    }

}
