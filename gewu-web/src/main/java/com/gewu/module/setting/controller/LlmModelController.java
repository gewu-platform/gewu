package com.gewu.module.setting.controller;

import com.gewu.common.R;
import com.gewu.module.setting.entity.LlmModel;
import com.gewu.module.setting.entity.ModelPricing;
import com.gewu.module.setting.mapper.LlmModelMapper;
import com.gewu.module.setting.service.ModelPricingService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 模型条目与定价（V3.0.0 R1 T1.0/T1.1，仅 ADMIN）。
 * /api/settings/llm-models —— enterprise 分支（V101+ 拆表后的模型维度管理面）。
 */
@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
@PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:model:manage')")  // RBAC：租户管理员管本租户模型/供应商（llm_provider 租户行拦截隔离）
public class LlmModelController {

    private final LlmModelMapper llmModelMapper;
    private final ModelPricingService pricingService;

    /** 模型条目列表（供应商维度） */
    @GetMapping("/llm-models")
    public R<List<LlmModel>> list(@RequestParam(required = false) Long providerId) {
        var qw = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LlmModel>();
        if (providerId != null) {
            qw.eq(LlmModel::getProviderId, providerId);
        }
        qw.orderByAsc(LlmModel::getProviderId).orderByAsc(LlmModel::getModelRef);
        return R.success(llmModelMapper.selectList(qw));
    }

    /** 调价（写历史 + 刷快照 + 审计） */
    @PostMapping("/llm-models/{id}/pricing")
    public R<ModelPricing> setPricing(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        BigDecimal input = toPrice(body.get("inputPrice"));
        BigDecimal output = toPrice(body.get("outputPrice"));
        BigDecimal cached = toPrice(body.get("cachedInputPrice"));
        String note = body.get("note") != null ? String.valueOf(body.get("note")) : null;
        return R.success(pricingService.setPrice(id, input, output, cached, note));
    }

    /** 调价历史 */
    @GetMapping("/llm-models/{id}/pricing/history")
    public R<List<ModelPricing>> pricingHistory(@PathVariable Long id) {
        return R.success(pricingService.history(id));
    }

    private BigDecimal toPrice(Object v) {
        if (v == null) {
            return null;
        }
        return new BigDecimal(String.valueOf(v));
    }
}
