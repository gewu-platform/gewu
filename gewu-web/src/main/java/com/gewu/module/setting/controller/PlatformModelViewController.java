package com.gewu.module.setting.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.R;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.setting.entity.LlmModel;
import com.gewu.module.setting.mapper.LlmModelMapper;
import com.gewu.module.setting.mapper.LlmProviderMapper;
import com.gewu.module.setting.entity.LlmProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.0.1 B4.1：平台模型只读视图（租户管理员可达性缺口修复）。
 *
 * <p>现状诊断：模型条目挂在平台级 provider（llm_provider 行）下，llm_model 行本身尚未建立，
 * {@code GET /api/settings/llm-models} 对租户管理员恒返回 {@code []}——pricing-alerts
 * 补救指令（POST /api/settings/llm-models/{id}/pricing）无法闭环。</p>
 *
 * <p>方案：为 TENANT_ADMIN（tenant:model:manage）提供<b>平台模型清单只读视图</b>——
 * 合并 llm_model 条目与平台 provider 兜底行（model_name 降级视图），一律脱敏：
 * 不透出 api_key_enc / api_keys 等任何凭据字段。本轮只做后端端点 + 读审计；
 * R4 计费视图前端与租户定价绑定后接。</p>
 *
 * <p>租户上下文旁路说明：本端点为只读平台清单语义，读 llm_provider 前临时清空
 * TenantContext（llm_provider 在租户行拦截白名单内，租户上下文下只能看到本租户行；
 * 平台 provider 行 tenant_id=1）。清除动作恢复原值，只影响本请求栈内查询。</p>
 */
@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
@PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:model:manage')")
public class PlatformModelViewController {

    private final LlmModelMapper llmModelMapper;
    private final LlmProviderMapper providerMapper;
    private final AuditService auditService;

    /** 平台模型只读清单（脱敏；name 过滤可选，前缀模糊匹配 model_ref/display_name/别名） */
    @GetMapping("/platform-models")
    public R<List<Map<String, Object>>> platformModels(@RequestParam(required = false) String name) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();

        // ① 拆表后的模型条目（llm_model；当前存量 0 行，端点就绪供 R4 前端接线）
        List<LlmModel> models;
        // ② 平台 provider 兜底行（存量模型挂 provider.model_name；上下文旁路读全平台行）
        List<LlmProvider> providers;
        Long prev = com.gewu.infrastructure.tenant.TenantContext.get();
        try {
            com.gewu.infrastructure.tenant.TenantContext.clear();
            models = llmModelMapper.selectList(new LambdaQueryWrapper<LlmModel>()
                    .orderByAsc(LlmModel::getProviderId).orderByAsc(LlmModel::getModelRef));
            providers = providerMapper.selectList(new LambdaQueryWrapper<LlmProvider>()
                    .orderByAsc(LlmProvider::getId));
        } finally {
            if (prev != null) {
                com.gewu.infrastructure.tenant.TenantContext.set(prev);
            } else {
                com.gewu.infrastructure.tenant.TenantContext.clear();
            }
        }

        // 脱敏映射：llm_model 不含凭据字段，直接白名单字段输出
        for (LlmModel m : models) {
            if (!matches(name, m.getModelRef(), m.getDisplayName(), m.getAlias())) {
                continue;
            }
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("kind", "model");
            x.put("id", m.getId());
            x.put("providerId", m.getProviderId());
            x.put("modelRef", m.getModelRef());
            x.put("displayName", m.getDisplayName());
            x.put("alias", m.getAlias());
            x.put("mode", m.getMode());
            x.put("status", m.getStatus());
            x.put("pricing", m.getPricing());
            x.put("source", m.getSource());
            x.put("providerName", providers.stream()
                    .filter(p -> p.getId().equals(m.getProviderId()))
                    .findFirst().map(LlmProvider::getName).orElse(null));
            out.add(x);
        }
        // 平台 provider 兜底行：只透出模型标识与能力，凭据字段（api_key_enc/api_keys）绝不输出
        for (LlmProvider p : providers) {
            if (p.getModelName() == null || p.getModelName().isBlank()
                    || !matches(name, p.getModelName(), p.getName(), null)) {
                continue;
            }
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("kind", "provider-fallback");
            x.put("id", p.getId());
            x.put("providerId", p.getId());
            x.put("providerName", p.getName());
            x.put("providerType", p.getProviderType());
            x.put("modelRef", p.getModelName());
            x.put("displayName", p.getModelName());
            x.put("mode", p.getMode());
            x.put("status", Boolean.TRUE.equals(p.getIsActive()) ? "active" : "inactive");
            x.put("pricing", null);
            x.put("source", "provider");
            out.add(x);
        }

        auditService.record("platform.model_view_read", "llm_model", null,
                Map.of("count", out.size(), "filter", name == null ? "" : name), true);
        return R.success(out);
    }

    private boolean matches(String filter, String... candidates) {
        if (filter == null || filter.isBlank()) {
            return true;
        }
        String f = filter.toLowerCase();
        for (String c : candidates) {
            if (c != null && c.toLowerCase().contains(f)) {
                return true;
            }
        }
        return false;
    }
}
