package com.gewu.module.setting.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.GewuCrypto;
import com.gewu.module.setting.dto.LlmProviderSaveRequest;
import com.gewu.module.setting.dto.LlmProviderView;
import com.gewu.module.setting.entity.LlmProvider;
import com.gewu.module.setting.mapper.LlmProviderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 模型配置 CRUD 服务（T3）
 *
 * <p>所有写操作事务内落库、事务后触发 {@link ModelProviderService#onConfigChanged()} 动态生效。
 * 密钥只进不出：保存时 AES-256-GCM 加密落库，查询仅返回掩码。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmProviderService {

    private final LlmProviderMapper providerMapper;
    private final ModelProviderService modelProviderService;

    /**
     * 全量列表（前端按 providerType 分组渲染）
     */
    public List<LlmProviderView> listAll() {
        return providerMapper.selectList(new LambdaQueryWrapper<LlmProvider>()
                        .orderByAsc(LlmProvider::getProviderType)
                        .orderByDesc(LlmProvider::getIsActive)
                        .orderByAsc(LlmProvider::getId))
                .stream().map(this::toView).toList();
    }

    /**
     * 新增配置
     */
    @Transactional
    public LlmProviderView create(LlmProviderSaveRequest req) {
        validate(req, null);
        // 名称唯一校验（DB 也有 uk，提前给出友好错误）
        Long dup = providerMapper.selectCount(new LambdaQueryWrapper<LlmProvider>()
                .eq(LlmProvider::getName, req.getName()));
        if (dup > 0) {
            throw new IllegalArgumentException("配置名称已存在: " + req.getName());
        }

        LlmProvider entity = new LlmProvider();
        copyFromRequest(req, entity);
        // 新增必须提供 key
        if (!StringUtils.hasText(req.getApiSpecialKey())) {
            throw new IllegalArgumentException("新增配置必须提供 API Key");
        }
        entity.setApiKeyEnc(GewuCrypto.encrypt(req.getApiSpecialKey().trim()));
        entity.setIsActive(Boolean.TRUE.equals(req.getIsActive()));

        providerMapper.insert(entity);
        deactivateOthersIfNeeded(entity);
        modelProviderService.onConfigChanged();
        log.info("[T3] 新增模型配置: type={}, name={}", entity.getProviderType(), entity.getName());
        return toView(entity);
    }

    /**
     * 更新配置（apiSpecialKey 为空 = 保持原 key）
     */
    @Transactional
    public LlmProviderView update(Long id, LlmProviderSaveRequest req) {
        LlmProvider exist = providerMapper.selectById(id);
        if (exist == null) {
            throw new IllegalArgumentException("配置不存在: id=" + id);
        }
        validate(req, id);
        Long dup = providerMapper.selectCount(new LambdaQueryWrapper<LlmProvider>()
                .eq(LlmProvider::getName, req.getName())
                .ne(LlmProvider::getId, id));
        if (dup > 0) {
            throw new IllegalArgumentException("配置名称已存在: " + req.getName());
        }

        copyFromRequest(req, exist);
        if (StringUtils.hasText(req.getApiSpecialKey())) {
            exist.setApiKeyEnc(GewuCrypto.encrypt(req.getApiSpecialKey().trim()));
        } // else 保持原 apiKeyEnc
        exist.setIsActive(Boolean.TRUE.equals(req.getIsActive()));

        providerMapper.updateById(exist);
        deactivateOthersIfNeeded(exist);
        modelProviderService.onConfigChanged();
        log.info("[T3] 更新模型配置: id={}, name={}", id, exist.getName());
        return toView(exist);
    }

    /**
     * 删除配置；激活行删除后回退：chat 侧恢复 yml activeModel（清 DB 激活标记即可，工厂自然回 yml 值）
     */
    @Transactional
    public void delete(Long id) {
        LlmProvider exist = providerMapper.selectById(id);
        if (exist == null) {
            return;
        }
        providerMapper.deleteById(id);
        modelProviderService.onConfigChanged();
        log.info("[T3] 删除模型配置: id={}, name={}, type={}", id, exist.getName(), exist.getProviderType());
    }

    /**
     * 激活指定配置（同 type 下互斥）
     */
    @Transactional
    public void activate(Long id) {
        LlmProvider exist = providerMapper.selectById(id);
        if (exist == null) {
            throw new IllegalArgumentException("配置不存在: id=" + id);
        }
        // 同 type 全部下线
        providerMapper.selectList(new LambdaQueryWrapper<LlmProvider>()
                        .eq(LlmProvider::getProviderType, exist.getProviderType()))
                .forEach(p -> {
                    if (Boolean.TRUE.equals(p.getIsActive())) {
                        p.setIsActive(false);
                        providerMapper.updateById(p);
                    }
                });
        exist.setIsActive(true);
        providerMapper.updateById(exist);
        modelProviderService.onConfigChanged();
        log.info("[T3] 激活模型配置: type={}, name={}", exist.getProviderType(), exist.getName());
    }

    // ==================== 私有辅助 ====================

    /**
     * 激活行互斥：本行激活时把同 type 其他行下线（uk_llm_provider_active_type 部分唯一索引兜底）
     */
    private void deactivateOthersIfNeeded(LlmProvider entity) {
        if (!Boolean.TRUE.equals(entity.getIsActive())) {
            return;
        }
        providerMapper.selectList(new LambdaQueryWrapper<LlmProvider>()
                        .eq(LlmProvider::getProviderType, entity.getProviderType())
                        .ne(LlmProvider::getId, entity.getId()))
                .forEach(p -> {
                    if (Boolean.TRUE.equals(p.getIsActive())) {
                        p.setIsActive(false);
                        providerMapper.updateById(p);
                    }
                });
    }

    private void copyFromRequest(LlmProviderSaveRequest req, LlmProvider entity) {
        entity.setName(req.getName().trim());
        entity.setProviderType(req.getProviderType());
        entity.setVendor(StringUtils.hasText(req.getVendor()) ? req.getVendor() : "volcengine");
        entity.setBaseUrl(req.getBaseUrl());
        entity.setModelName(req.getModelName());
        entity.setDimension(req.getDimension());
        entity.setMode(req.getMode());
        entity.setTemperature(req.getTemperature());
        entity.setMaxTokens(req.getMaxTokens());
        entity.setDescription(req.getDescription());
        // V2.24.0 T1.5：capabilities 白名单校验后落库（jsonb 经 typeHandler 写字符串）
        entity.setCapabilities(serializeCapabilities(req.getCapabilities(), req.getProviderType()));
        // V2.24.0 R4：fallback 链（仅编辑模式提交）——成员校验：必须是已存在的 chat 模型、排除自身、去重保序；
// 否则运行时链切换到未知模型只会报"未知模型 ID"（配置时拦截，对齐 openclaw models set 的 catalog 校验语义）
        if (req.getFallbackNames() != null) {
            String self = entity.getName();
            java.util.Set<String> existingChat = providerMapper.selectList(new LambdaQueryWrapper<LlmProvider>()
                            .eq(LlmProvider::getProviderType, "chat")).stream()
                    .map(LlmProvider::getName).collect(java.util.stream.Collectors.toSet());
            java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
            for (String n : req.getFallbackNames()) {
                if (n == null || n.isBlank()) {
                    continue;
                }
                if (n.equals(self)) {
                    throw new IllegalArgumentException("回退链不能包含自身: " + n);
                }
                if (!existingChat.contains(n)) {
                    throw new IllegalArgumentException("回退链成员不存在或非 chat 模型: " + n
                            + "（可用: " + String.join(", ", existingChat) + "）");
                }
                seen.add(n);
            }
            java.util.List<String> chain = new java.util.ArrayList<>(seen);
            // 注意：updateById 忽略 null 字段——清空链必须写 "[]" 而非 null（与 pin 清除同款坑）
            try {
                entity.setFallbackNames(chain.isEmpty()
                        ? "[]" : new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(chain));
            } catch (Exception e) {
                log.warn("fallbackNames 序列化失败（跳过）：{}", e.getMessage());
            }
        }
    }

    /**
     * 保存前校验（必填与取值域）
     */
    private void validate(LlmProviderSaveRequest req, Long excludeId) {
        if (!StringUtils.hasText(req.getName())) {
            throw new IllegalArgumentException("配置名称必填");
        }
        // V2.9.0 R1 T1.3：rerank 凭据同样复用本表，按 vendor（aliyun/zhipu）路由 Provider
        if (!"chat".equals(req.getProviderType()) && !"embedding".equals(req.getProviderType())
                && !"rerank".equals(req.getProviderType())) {
            throw new IllegalArgumentException("providerType 必须为 chat、embedding 或 rerank");
        }
        if (!StringUtils.hasText(req.getBaseUrl())) {
            throw new IllegalArgumentException("Base URL 必填");
        }
        if (!StringUtils.hasText(req.getModelName())) {
            throw new IllegalArgumentException("模型名称必填");
        }
        // V2.24.0 T1.5：capabilities 白名单（embedding/rerank 无图片/音频语义）
        if (req.getCapabilities() != null) {
            java.util.List<String> allowed = java.util.List.of("text", "image", "audio", "video", "tool_call", "reasoning");
            for (String cap : req.getCapabilities()) {
                if (!allowed.contains(cap)) {
                    throw new IllegalArgumentException("非法能力声明: " + cap + "（允许: text/image/audio/video/tool_call/reasoning）");
                }
            }
            if (!"chat".equals(req.getProviderType())
                    && req.getCapabilities().stream().anyMatch(c -> "image".equals(c) || "audio".equals(c) || "video".equals(c))) {
                throw new IllegalArgumentException("embedding/rerank 模型不支持声明 image/audio/video 能力");
            }
        }
        if ("embedding".equals(req.getProviderType())
                && !StringUtils.hasText(req.getMode())) {
            // mode 缺省给 multimodal（与 yml 默认一致）
            req.setMode("multimodal");
        }
    }

    /**
     * 实体 → 视图（掩码处理密钥）
     */
    private LlmProviderView toView(LlmProvider entity) {
        LlmProviderView v = new LlmProviderView();
        v.setId(entity.getId());
        v.setName(entity.getName());
        v.setProviderType(entity.getProviderType());
        v.setVendor(entity.getVendor());
        v.setBaseUrl(entity.getBaseUrl());
        String enc = entity.getApiKeyEnc();
        boolean has = StringUtils.hasText(enc);
        v.setHasApiKey(has);
        v.setApiKeyMasked(has ? maskKey(enc) : null);
        v.setModelName(entity.getModelName());
        v.setDimension(entity.getDimension());
        v.setMode(entity.getMode());
        v.setCapabilities(parseCapabilities(entity.getCapabilities()));
        // V2.24.0 R4：fallback 链回填
        if (entity.getFallbackNames() != null && !entity.getFallbackNames().isBlank()) {
            try {
                v.setFallbackNames(new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                        entity.getFallbackNames(), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<String>>() {}));
            } catch (Exception e) { /* 解析失败不回填 */ }
        }
        v.setTemperature(entity.getTemperature());
        v.setMaxTokens(entity.getMaxTokens());
        v.setDescription(entity.getDescription());
        v.setIsActive(entity.getIsActive());
        v.setCreateTime(entity.getCreateTime());
        v.setUpdateTime(entity.getUpdateTime());
        return v;
    }

    /**
     * 密钥掩码：密文无法反推明文前缀，统一展示 **** + 尾 4（取密文尾 4 无泄露意义，仅表意「已配置」）；
     * 为避免误导，掩码固定为 sk-****（不展示尾部）
     */
    private String maskKey(String enc) {
        return "sk-****";
    }

    /**
     * V2.24.0：capabilities List → jsonb 字符串（null/空 = 默认 ["text"]）
     */
    private String serializeCapabilities(java.util.List<String> caps, String providerType) {
        java.util.List<String> effective = (caps == null || caps.isEmpty())
                ? java.util.List.of("text") : caps;
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(effective);
        } catch (Exception e) {
            throw new IllegalArgumentException("capabilities 序列化失败", e);
        }
    }

    /**
     * V2.24.0 R4：按模型 name 读 fallback 链（jsonb 数组；无配置/非 chat 行返回空）
     */
    public java.util.List<String> resolveFallbackChain(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return java.util.List.of();
        }
        LlmProvider p = providerMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LlmProvider>()
                .eq(LlmProvider::getName, modelId)
                .eq(LlmProvider::getProviderType, "chat"));
        if (p == null || p.getFallbackNames() == null || p.getFallbackNames().isBlank()) {
            return java.util.List.of();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                    p.getFallbackNames(), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<String>>() {});
        } catch (Exception e) {
            return java.util.List.of();
        }
    }

    /**
     * V2.24.0：jsonb 字符串 → List（解析失败降级默认 text，不阻断列表）
     */
    private java.util.List<String> parseCapabilities(String json) {
        if (json == null || json.isBlank()) {
            return java.util.List.of("text");
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                    json, new com.fasterxml.jackson.core.type.TypeReference<java.util.List<String>>() {});
        } catch (Exception e) {
            return java.util.List.of("text");
        }
    }
}
