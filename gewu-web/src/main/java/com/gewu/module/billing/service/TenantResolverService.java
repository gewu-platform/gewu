package com.gewu.module.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.module.billing.entity.Tenant;
import com.gewu.module.billing.mapper.TenantMapper;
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
}
