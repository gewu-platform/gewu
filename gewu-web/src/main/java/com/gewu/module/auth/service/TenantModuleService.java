package com.gewu.module.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.module.auth.entity.SysModule;
import com.gewu.module.auth.entity.TenantModule;
import com.gewu.module.auth.mapper.SysModuleMapper;
import com.gewu.module.auth.mapper.TenantModuleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 租户级模块开通服务（V3.0.0 R4.6）。
 *
 * <p>租户管理员可开通/关闭本租户目录内非平台专属模块；平台管理员可管任意租户。
 * 生效机制：{@link #enabledPermissionCodes} 在授权组装点（PermissionService）做
 * 「有效权限点 = 用户权限点 ∩ 已开通模块聚合权限点」——模块关闭即菜单消失 + API 拦截。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantModuleService {

    private final SysModuleMapper moduleMapper;
    private final TenantModuleMapper tenantModuleMapper;

    /** 目录条目视图：模块 + 该租户开通状态 */
    public record ModuleView(String code, String name, boolean platformOnly,
                             String permissionCodes, int sort, boolean enabled) {}

    /** 租户创建时开通默认模块集（default_enabled=1）——幂等 */
    @Transactional
    public void ensureDefaults(Long tenantId) {
        List<SysModule> defaults = moduleMapper.selectList(new LambdaQueryWrapper<SysModule>()
                .eq(SysModule::getDefaultEnabled, 1));
        for (SysModule m : defaults) {
            var existing = tenantModuleMapper.selectOne(new LambdaQueryWrapper<TenantModule>()
                    .eq(TenantModule::getTenantId, tenantId)
                    .eq(TenantModule::getModuleCode, m.getCode()).last("LIMIT 1"));
            if (existing == null) {
                TenantModule tm = new TenantModule();
                tm.setTenantId(tenantId);
                tm.setModuleCode(m.getCode());
                tm.setEnabled(1);
                tm.setCreateTime(LocalDateTime.now());
                tenantModuleMapper.insert(tm);
            }
        }
    }

    /** 目录 + 指定租户开通状态（平台管理员可跨租户查） */
    public List<ModuleView> catalog(Long tenantId) {
        List<SysModule> modules = moduleMapper.selectList(new LambdaQueryWrapper<SysModule>()
                .orderByAsc(SysModule::getSort));
        Set<String> enabled = enabledModuleCodes(tenantId);
        return modules.stream()
                .map(m -> new ModuleView(m.getCode(), m.getName(),
                        m.getPlatformOnly() != null && m.getPlatformOnly() == 1,
                        m.getPermissionCodes(), m.getSort() == null ? 0 : m.getSort(),
                        enabled.contains(m.getCode())))
                .toList();
    }

    /** 租户已开通模块 code 集 */
    public Set<String> enabledModuleCodes(Long tenantId) {
        Set<String> codes = new HashSet<>();
        for (TenantModule tm : tenantModuleMapper.selectList(new LambdaQueryWrapper<TenantModule>()
                .eq(TenantModule::getTenantId, tenantId)
                .eq(TenantModule::getEnabled, 1))) {
            codes.add(tm.getModuleCode());
        }
        return codes;
    }

    /**
     * 已开通模块聚合的权限点集；返回 null = 无开通行（V118 前存量旁路，全放行兼容）。
     * 供授权组装点过滤（PermissionService）。
     */
    public Set<String> enabledPermissionCodes(Long tenantId) {
        List<TenantModule> rows = tenantModuleMapper.selectList(new LambdaQueryWrapper<TenantModule>()
                .eq(TenantModule::getTenantId, tenantId)
                .eq(TenantModule::getEnabled, 1));
        if (rows.isEmpty()) {
            return null; // 无开通记录：旁路（升级兼容，不误伤存量租户）
        }
        Set<String> allowed = new HashSet<>();
        Set<String> enabledModules = new HashSet<>();
        for (TenantModule tm : rows) {
            enabledModules.add(tm.getModuleCode());
        }
        for (SysModule m : moduleMapper.selectList(null)) {
            if (!enabledModules.contains(m.getCode()) || m.getPermissionCodes() == null
                    || m.getPermissionCodes().isBlank()) {
                continue;
            }
            Arrays.stream(m.getPermissionCodes().split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).forEach(allowed::add);
        }
        return allowed;
    }

    /**
     * 开通/关闭模块：平台管理员（settings:manage）可操作平台专属模块与任意租户；
     * 租户管理员仅本租户且平台专属模块不可操作。
     */
    @Transactional
    public void setModule(Long tenantId, String moduleCode, boolean enabled, boolean platformAdmin) {
        SysModule module = moduleMapper.selectOne(new LambdaQueryWrapper<SysModule>()
                .eq(SysModule::getCode, moduleCode).last("LIMIT 1"));
        if (module == null) {
            throw new BizException(404, "模块不存在: " + moduleCode);
        }
        boolean platformOnly = module.getPlatformOnly() != null && module.getPlatformOnly() == 1;
        if (platformOnly && !platformAdmin) {
            throw new BizException(403, "平台专属模块不可由租户开通: " + moduleCode);
        }
        if (!platformAdmin) {
            long current = TenantContextSafe();
            if (tenantId != current) {
                throw new BizException(403, "无权操作其他租户的模块开通");
            }
        }
        var existing = tenantModuleMapper.selectOne(new LambdaQueryWrapper<TenantModule>()
                .eq(TenantModule::getTenantId, tenantId)
                .eq(TenantModule::getModuleCode, moduleCode).last("LIMIT 1"));
        if (existing == null) {
            TenantModule tm = new TenantModule();
            tm.setTenantId(tenantId);
            tm.setModuleCode(moduleCode);
            tm.setEnabled(enabled ? 1 : 0);
            tm.setCreateTime(LocalDateTime.now());
            tenantModuleMapper.insert(tm);
        } else {
            existing.setEnabled(enabled ? 1 : 0);
            tenantModuleMapper.updateById(existing);
        }
        log.info("[TenantModule] 模块开通变更：tenant={}, module={}, enabled={}", tenantId, moduleCode, enabled);
    }

    private long TenantContextSafe() {
        Long v = com.gewu.infrastructure.tenant.TenantContext.get();
        return (v != null && v > 0) ? v : 1L;
    }
}
