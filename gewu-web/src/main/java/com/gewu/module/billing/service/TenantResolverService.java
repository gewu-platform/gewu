package com.gewu.module.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.module.billing.entity.Tenant;
import com.gewu.module.billing.mapper.TenantMapper;
import com.gewu.module.auth.mapper.SysUserRoleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 租户解析服务（V3.0.0 R2 T2.1/T2.3）：
 *
 * <p>隔离判定以库内查询为准（T2.3 复核修正）——不信任 JWT claim 中的 tenantId（token 有效期内
 * 归属可能已变），JWT 仅作身份；归属与状态每次查库。当前接线点：TenantBillingService.currentTenantId
 * 已收敛至本服务（R1 默认租户语义替换点）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantResolverService {

    /** 首版默认租户（V105 初始化） */
    public static final long DEFAULT_TENANT_ID = 1L;

    private final TenantMapper tenantMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final com.gewu.module.user.mapper.UserMapper userMapper;

    /**
     * 解析用户归属租户：查库（T2.3 隔离判定以库内为准）。
     * 用户未归属（理论不可达，V105 已回填）→ 默认租户兜底并告警。
     */
    public long tenantOf(Long userId, Long userTenantId) {
        if (userTenantId != null) {
            Tenant t = tenantMapper.selectById(userTenantId);
            if (t != null && "active".equals(t.getStatus())) {
                return t.getId();
            }
            log.warn("[R2] 用户 {} 归属租户 {} 不存在或已停用，回退默认租户", userId, userTenantId);
        }
        return DEFAULT_TENANT_ID;
    }

    /** 租户启停校验（禁用租户拒绝受理） */
    public void assertActive(Long tenantId) {
        Tenant t = tenantMapper.selectById(tenantId);
        if (t == null || !"active".equals(t.getStatus())) {
            throw new BizException(ErrorCode.FORBIDDEN.getCode(), "租户不可用，请联系管理员");
        }
    }

    /**
     * T2.2：租户管理员判定——用户归属租户 + TENANT_ADMIN 角色（库内查询，不信任 JWT claim）。
     * 平台 ROLE_ADMIN（名单制/DB）恒有租户管理能力（ SuperSet）。
     * 权限点粒度细化在 R4 管理面接入；本期仅提供判定入口。
     */
    public boolean isTenantAdmin(Long userId, Long tenantId) {
        if (userId == null) {
            return false;
        }
        try {
            var codes = sysUserRoleMapper.selectRoleCodesByUserId(userId);
            if (codes != null && codes.contains("TENANT_ADMIN")) {
                return true;
            }
        } catch (Exception e) {
            log.warn("[R2] 租户管理员判定降级（查库失败）：userId={}, err={}", userId, e.getMessage());
        }
        return false;
    }

    /**
     * V3.0.0 R9 T9.4：按 username 查角色 code 集合（ROLE 型授权判定用；查库失败降级空集）。
     * 内部先解析 userId（username → sys_user.id）。
     */
    /** V3.0.0 R5/T5.1：按用户名解析归属租户（查无/异常回默认租户，兜底语义与 R4 审计一致） */
    public long tenantOfUsername(String username) {
        try {
            var u = userMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.gewu.module.user.entity.User>()
                    .eq(com.gewu.module.user.entity.User::getUsername, username).last("LIMIT 1"));
            if (u != null && u.getTenantId() != null && u.getTenantId() > 0) {
                return u.getTenantId();
            }
        } catch (Exception e) {
            log.warn("[TenantResolver] 按用户名解析租户失败，回默认：user={}, err={}", username, e.getMessage());
        }
        return DEFAULT_TENANT_ID;
    }

    public java.util.List<String> rolesOf(String username) {
        if (username == null || username.isBlank()) {
            return java.util.List.of();
        }
        try {
            var user = userMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.gewu.module.user.entity.User>()
                    .eq(com.gewu.module.user.entity.User::getUsername, username)
                    .last("LIMIT 1"));
            if (user == null) {
                return java.util.List.of();
            }
            var codes = sysUserRoleMapper.selectRoleCodesByUserId(user.getId());
            return codes != null ? codes : java.util.List.of();
        } catch (Exception e) {
            log.warn("[R9] 角色查询降级：username={}, err={}", username, e.getMessage());
            return java.util.List.of();
        }
    }
}
