package com.gewu.module.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.billing.entity.Tenant;
import com.gewu.module.billing.mapper.TenantMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 租户管理（V3.0.0 R4 T4.1，平台 ADMIN）：建租户/启停/充值配额。
 * 首版"一人一租户"，此服务是平台管理面的写入口（复用 TenantBillingService.recharge 走审计）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantAdminService {

    private final TenantMapper tenantMapper;
    private final TenantBillingService billingService;
    private final com.gewu.module.auth.service.TenantModuleService tenantModuleService;
    private final AuditService auditService;
    private final com.gewu.module.user.mapper.UserMapper userMapper;
    private final com.gewu.module.auth.mapper.SysRoleMapper roleMapper;
    private final com.gewu.module.auth.mapper.SysUserRoleMapper userRoleMapper;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    /** 建租户（名唯一）；初始化余额行（0 元） */
    @Transactional
    public Tenant create(String name) {
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "租户名必填");
        }
        Long dup = tenantMapper.selectCount(new LambdaQueryWrapper<Tenant>().eq(Tenant::getName, name.trim()));
        if (dup > 0) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "租户名已存在: " + name);
        }
        Tenant t = new Tenant();
        t.setName(name.trim());
        t.setStatus("active");
        t.setPlan("standard");
        tenantMapper.insert(t);
        billingService.ensureBalance(t.getId());
        // V3.0.0 R4.6：租户创建默认开通基础菜单模块集（对话/知识库/Prompt/监控/Agent/模型/工作流/调度/Bot/企业化管理）
        tenantModuleService.ensureDefaults(t.getId());
        // V3.0.0 企业化重构：建租户自动创建默认「租户」角色的主/管理账号（账号挂新租户下）
        var primary = createPrimaryAccount(t.getId(), name.trim());
        auditService.record("billing.tenant_create", "tenant", String.valueOf(t.getId()),
                java.util.Map.of("name", t.getName(), "primaryAccount", primary.username()), true);
        log.info("[R4] 租户创建: id={}, name={}, primaryAccount={}", t.getId(), t.getName(), primary.username());
        return t;
    }

    /**
     * V3.0.0：建租户自动创建主账号（绑内置「租户」角色，作为该租户主/管理账号）。
     * 用户名默认取租户名（冲突时追加租户 id 后缀）；随机初始口令由调用方透出给平台管理员。
     */
    @SuppressWarnings("unchecked")
    private PrimaryAccount createPrimaryAccount(Long tenantId, String tenantName) {
        String username = tenantName;
        Long dup = userMapper.selectCount(new LambdaQueryWrapper<com.gewu.module.user.entity.User>()
                .eq(com.gewu.module.user.entity.User::getUsername, username));
        if (dup > 0) {
            username = tenantName + "_t" + tenantId;
        }
        String rawPassword = "Gw@" + java.util.UUID.randomUUID().toString().substring(0, 8);
        com.gewu.module.user.entity.User u = new com.gewu.module.user.entity.User();
        u.setUsername(username);
        u.setNickname(tenantName + " 主账号");
        u.setEmail("tenant" + tenantId + "@tenant.local");
        u.setTenantId(tenantId);
        u.setStatus(1);
        u.setUserType("human");
        u.setCreateTime(java.time.LocalDateTime.now());
        u.setPassword(passwordEncoder.encode(rawPassword));
        userMapper.insert(u);
        // 绑内置「租户」角色（tenant_id NULL，code=TENANT）
        com.gewu.module.auth.entity.SysRole tenantRole = roleMapper.selectOne(
                new LambdaQueryWrapper<com.gewu.module.auth.entity.SysRole>()
                        .eq(com.gewu.module.auth.entity.SysRole::getCode, "TENANT")
                        .isNull(com.gewu.module.auth.entity.SysRole::getTenantId)
                        .last("LIMIT 1"));
        if (tenantRole != null) {
            com.gewu.module.auth.entity.SysUserRole ur = new com.gewu.module.auth.entity.SysUserRole();
            ur.setUserId(u.getId());
            ur.setRoleId(tenantRole.getId());
            userRoleMapper.insert(ur);
        } else {
            log.warn("[R4] 内置租户角色缺失，主账号未绑角色: tenantId={}", tenantId);
        }
        lastPrimary.set(new PrimaryAccount(username, rawPassword));
        return new PrimaryAccount(username, rawPassword);
    }

    /** 主账号创建结果（明文初始口令仅此一次透出） */
    public record PrimaryAccount(String username, String password) {}

    /** 最近一次建租户创建的主账号（controller 透传用；同线程事务内） */
    private final ThreadLocal<PrimaryAccount> lastPrimary = new ThreadLocal<>();

    public PrimaryAccount lastPrimaryAccount() {
        PrimaryAccount p = lastPrimary.get();
        lastPrimary.remove();
        return p;
    }

    /** 启停（disabled 拒绝受理：TenantResolverService.assertActive） */
    @Transactional
    public void setStatus(Long tenantId, String status) {
        if (!"active".equals(status) && !"disabled".equals(status)) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "status 必须为 active/disabled");
        }
        Tenant t = tenantMapper.selectById(tenantId);
        if (t == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "租户不存在: " + tenantId);
        }
        t.setStatus(status);
        tenantMapper.updateById(t);
        auditService.record("billing.tenant_status", "tenant", String.valueOf(tenantId),
                java.util.Map.of("status", status), true);
        log.info("[R4] 租户 {} 状态: {}", tenantId, status);
    }

    /** 租户清单（含余额概览） */
    public List<java.util.Map<String, Object>> listWithBalance() {
        List<Tenant> tenants = tenantMapper.selectList(new LambdaQueryWrapper<Tenant>()
                .orderByAsc(Tenant::getId));
        return tenants.stream().map(t -> {
            var b = billingService.ensureBalance(t.getId());
            java.util.Map<String, Object> m = new java.util.HashMap<>();
            m.put("id", t.getId());
            m.put("name", t.getName());
            m.put("status", t.getStatus());
            m.put("plan", t.getPlan());
            m.put("balance", b.getBalance());
            m.put("totalCharged", b.getTotalCharged());
            m.put("totalSpent", b.getTotalSpent());
            return m;
        }).toList();
    }

    /** 充值（复用 TenantBillingService.recharge：审计在底层） */
    @Transactional
    public BigDecimal recharge(Long tenantId, BigDecimal amount, String note) {
        Tenant t = tenantMapper.selectById(tenantId);
        if (t == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "租户不存在: " + tenantId);
        }
        return billingService.recharge(tenantId, amount, note);
    }
}
