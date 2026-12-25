package com.gewu.module.setting.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.client.EmbeddingModelConfig;
import com.gewu.module.setting.config.ProviderSeedConfig.SeedProps;
import com.gewu.client.LangChain4jConfig;
import com.gewu.common.GewuCrypto;
import com.gewu.module.setting.entity.LlmProvider;
import com.gewu.module.setting.mapper.LlmProviderMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;

/**
 * 模型配置中心服务（T3 核心：配置来源从 yml 单源升级为 DB 优先 + yml 兜底）
 *
 * <p>职责边界（关键设计）：</p>
 * <ul>
 *   <li><b>chat 侧</b>：DB 的 chat 配置 <b>merge 进</b> {@link LangChain4jConfig#getModels()}，
 *       激活行覆盖 {@code activeModel}——全部消费方（ConversationService/ChatController/AgentService…）
 *       继续经工厂取模型与校验 {@code getModels().containsKey()}，<b>零改动</b>；
 *       thinking 压制、超时、重试等构建逻辑全部保留在工厂内部。</li>
 *   <li><b>embedding 侧</b>：本服务持有版本化缓存的单例替代品，消费方
 *       （KnowledgeBaseService/KnowledgeIndexingService）改为注入本服务取模型。</li>
 * </ul>
 *
 * <p>生效模型：任何写操作后 {@code version+1} 并清空工厂缓存——chat 模型实例由工厂的
 * computeIfAbsent 池按新配置自然重建；embedding 实例按 {@code configVersion} 失效重建。
 * 「动态生效」= 不重启进程，下一次调用即用新配置。</p>
 */
@Slf4j
@Service
@ConfigurationProperties(prefix = "langchain4j.embedding")
public class ModelProviderService {

    private final LlmProviderMapper providerMapper;
    private final LangChain4jConfig langChain4jConfig;
    private final EmbeddingModelConfig embeddingModelConfig;
    private final SeedProps seedProps;

    /**
     * embedding 配置版本号：任何 embedding 相关写操作 +1，
     * 缓存的 embedding 实例携带创建时版本，不匹配即重建。
     */
    private final AtomicLong embeddingConfigVersion = new AtomicLong(0);

    /** embedding 实例缓存（volatile 保证跨线程可见；V2.13.0 起为通用 OpenAI 兼容客户端） */
    private volatile EmbeddingModel cachedEmbeddingModel;
    private volatile long cachedAtVersion = -1;

    /** V2.15.0 R2：库级向量模型实例缓存（key=providerId，版本独立，避免污染全局缓存版本） */
    private final java.util.Map<Long, EmbeddingModel> libraryEmbeddingCache = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile long libraryCacheAtVersion = -1;

    // ---- EmbeddingModelConfig 同名属性（@ConfigurationProperties 直接绑定 yml embedding 段，作为 DB 兜底源）----
    private String baseUrl;
    private String apiKey;
    private String model;
    private int dimension = 2048;
    private String mode = "multimodal";

    public ModelProviderService(LlmProviderMapper providerMapper,
                                LangChain4jConfig langChain4jConfig,
                                EmbeddingModelConfig embeddingModelConfig,
                                SeedProps seedProps) {
        this.providerMapper = providerMapper;
        this.langChain4jConfig = langChain4jConfig;
        this.embeddingModelConfig = embeddingModelConfig;
        this.seedProps = seedProps;
    }

    // ==================== 生效链路 ====================

    /**
     * 将 DB 配置刷入运行时（应用启动时与每次写操作后调用）。
     * chat：merge 进工厂 models map + 激活行覆盖 activeModel；
     * embedding：bump 版本号使缓存实例失效（惰性重建）。
     */
    public synchronized void refresh() {
        List<LlmProvider> all = providerMapper.selectList(null);

        List<LlmProvider> chats = all.stream()
                .filter(p -> "chat".equals(p.getProviderType()))
                .toList();
        // P1/mid-04：copy-on-write——构建完整新 map 后整体替换引用，
        // 请求线程在替换前后各自读到一致快照（旧 clear/putAll 会暴露中间态）
        Map<String, LangChain4jConfig.ModelConfig> next = new java.util.concurrent.ConcurrentHashMap<>(seedProps.getModels());
        for (LlmProvider p : chats) {
            LangChain4jConfig.ModelConfig mc = toChatModelConfig(p);
            next.put(p.getName(), mc);
        }
        langChain4jConfig.setModels(next);
        // 激活行覆盖 activeModel（未标记激活或 DB 无 chat 配置时保持 yml 原值）
        chats.stream().filter(p -> Boolean.TRUE.equals(p.getIsActive()))
                .findFirst()
                .ifPresentOrElse(
                        p -> langChain4jConfig.setActiveModel(p.getName()),
                        () -> langChain4jConfig.setActiveModel(seedProps.getActiveModel()));

        boolean embeddingChanged = all.stream()
                .anyMatch(p -> "embedding".equals(p.getProviderType()));
        if (embeddingChanged) {
            embeddingConfigVersion.incrementAndGet();
        }
        log.info("[T3] 模型配置已刷新：chat={} 条（merge 进工厂），embedding 配置存在={}（版本 {}）",
                chats.size(), embeddingChanged, embeddingConfigVersion.get());
    }

    /**
     * DB 行 → 工厂 ModelConfig（解密 key；密文损坏时抛出带引导的异常）
     */
    private LangChain4jConfig.ModelConfig toChatModelConfig(LlmProvider p) {
        LangChain4jConfig.ModelConfig mc = new LangChain4jConfig.ModelConfig();
        mc.setProvider(p.getVendor());
        mc.setBaseUrl(p.getBaseUrl());
        mc.setApiKey(decryptKey(p));
        mc.setModelName(p.getModelName());
        mc.setTemperature(p.getTemperature() != null ? p.getTemperature().doubleValue() : 0.7);
        mc.setMaxTokens(p.getMaxTokens() != null ? p.getMaxTokens() : 1024);
        mc.setDescription(p.getDescription());
        // V2.24.0 T1.3：capabilities 透传（vision 校验读 DB 的关键链路）
        mc.setCapabilities(parseCapabilities(p.getCapabilities()));
        return mc;
    }

    /**
     * V2.24.0 T1.4：按模型 ID（provider name）解析能力集——vision 校验统一入口。
     * DB chat 行有 → 解析返回；无 → null（调用方回退 yml capability 兑底）。
     */
    public java.util.List<String> resolveCapabilities(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        LlmProvider p = providerMapper.selectOne(new LambdaQueryWrapper<LlmProvider>()
                .eq(LlmProvider::getName, modelId)
                .eq(LlmProvider::getProviderType, "chat"));
        return p == null ? null : parseCapabilities(p.getCapabilities());
    }

    /** jsonb 字符串 → List（解析失败降级默认 text） */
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

    // ==================== 消费方取模型入口 ====================

    /**
     * 获取当前生效的 embedding 模型（替代原 EmbeddingModelConfig 的 @Bean 单例注入）。
     * DB 有 embedding 配置 → 用 DB；否则回退 yml（原 @Bean 行为）。
     * 版本化缓存：配置版本与实例创建版本不一致时重建。
     */
    public EmbeddingModel getEmbeddingModel() {
        long version = embeddingConfigVersion.get();
        EmbeddingModel cached = cachedEmbeddingModel;
        if (cached != null && cachedAtVersion == version) {
            return cached;
        }
        synchronized (this) {
            version = embeddingConfigVersion.get();
            if (cachedEmbeddingModel != null && cachedAtVersion == version) {
                return cachedEmbeddingModel;
            }
            EmbeddingModel created = createEmbeddingModel();
            cachedEmbeddingModel = created;
            cachedAtVersion = version;
            log.info("[T3] embedding 模型实例已重建（配置版本 {}）", version);
            return created;
        }
    }

    /**
     * 构建当前生效配置的 embedding 实例——统一走通用 OpenAI 兼容客户端（V2.13.0 R2/T2.3）。
     * 任何暴露标准 /v1/embeddings 的端点均可接入（硅基流动/NewAPI 网关/OpenAI/智谱等），
     * 火山 text 模式端点同样兼容；multimodal 专用客户端已随本版本移除（老板决策）。
     */
    private EmbeddingModel createEmbeddingModel() {
        LlmProvider db = providerMapper.selectOne(new LambdaQueryWrapper<LlmProvider>()
                .eq(LlmProvider::getProviderType, "embedding")
                .orderByDesc(LlmProvider::getIsActive)
                .last("LIMIT 1"));
        if (db == null) {
            // yml 兜底：同样走通用客户端
            return openAiEmbedding(embeddingModelConfig.getBaseUrl(),
                    embeddingModelConfig.getApiKey(), embeddingModelConfig.getModel());
        }
        return openAiEmbedding(db.getBaseUrl(), decryptKey(db), db.getModelName());
    }

    /**
     * V2.15.0 R2/T2.2：按库解析 embedding 模型（三分支）——
     * ① 库配置了有效 embedding 供应商 → 用该供应商专属实例（按供应商 id 缓存）；
     * ② 库配置的供应商不存在/类型不符（被停用删除） → 返回 null（调用方降级 bm25-only）；
     * ③ 库未配置（null） → 全局默认（getEmbeddingModel()，行为与 V2.14.0 完全一致）。
     *
     * <p>专属实例按 providerId + 配置版本缓存（配置写操作 bump 版本后自然重建），
     * 每库一个实例而非每查询新建（OpenAiEmbeddingModel 内部持有 HTTP 连接池）。</p>
     *
     * @return 可用模型实例；库配置失效返回 null；未配置返回全局默认（永不返回 null 的分支）
     */
    public EmbeddingModel resolveEmbeddingModelForLibrary(Long embeddingProviderId) {
        if (embeddingProviderId == null) {
            return getEmbeddingModel();
        }
        long version = embeddingConfigVersion.get();
        boolean versionMatch = libraryCacheAtVersion == version;
        if (versionMatch && libraryEmbeddingCache.containsKey(embeddingProviderId)) {
            return libraryEmbeddingCache.get(embeddingProviderId);
        }
        synchronized (this) {
            version = embeddingConfigVersion.get();
            versionMatch = libraryCacheAtVersion == version;
            if (versionMatch && libraryEmbeddingCache.containsKey(embeddingProviderId)) {
                return libraryEmbeddingCache.get(embeddingProviderId);
            }
            // 配置版本变更 → 整个库级缓存重建（供应商被删/改配置后不能残留旧实例）
            if (!versionMatch) {
                libraryEmbeddingCache.clear();
                libraryCacheAtVersion = version;
            }
            LlmProvider db = providerMapper.selectById(embeddingProviderId);
            // 库绑定的供应商已删除/类型不符/已停用（T4.1 模型失效）：调用方降级 bm25-only。
            // V2.17.2/B7：停用（is_active=false）视同失效——不再新建实例。
            // 缓存失效结论用「失效标记键」表达（ConcurrentHashMap 不允许 null value）
            if (db == null || !"embedding".equals(db.getProviderType())
                    || !Boolean.TRUE.equals(db.getIsActive())) {
                log.warn("[V2.15.0] 库级向量模型失效: providerId={}（不存在/类型不符/已停用），降级 bm25-only",
                        embeddingProviderId);
                log.warn("[V2.15.0] 库级向量模型失效: providerId={}（不存在或类型不符），降级 bm25-only",
                        embeddingProviderId);
                libraryEmbeddingCache.remove(embeddingProviderId);
                return null;
            }
            EmbeddingModel created = openAiEmbedding(db.getBaseUrl(), decryptKey(db), db.getModelName());
            libraryEmbeddingCache.put(embeddingProviderId, created);
            log.info("[V2.15.0] 库级向量模型实例已构建: providerId={} name={} model={}",
                    embeddingProviderId, db.getName(), db.getModelName());
            return created;
        }
    }

    /**
     * 通用 OpenAI 兼容 embedding 客户端：baseUrl 到 /v1 层，客户端拼接 /embeddings；
     * 硅基流动（https://api.siliconflow.cn/v1）/NewAPI 网关/火山 text 模式均同构。
     */
    private EmbeddingModel openAiEmbedding(String baseUrl, String apiKey, String modelName) {
        String normalized = baseUrl == null ? null : baseUrl.replaceAll("/$", "");
        return OpenAiEmbeddingModel.builder()
                .baseUrl(normalized)
                .apiKey(apiKey)
                .modelName(modelName)
                .timeout(java.time.Duration.ofSeconds(60))
                // P1/mid-05：关闭请求/响应日志——embedding 内容可能含 PII/业务敏感文本，
                // DEBUG 落盘即泄露；排障时用抓包或临时改码
                .build();
    }

    // ==================== 写操作（触发刷新） ====================

    /**
     * 新增/更新后统一调用：version+1 + 清工厂缓存 + 重新 merge。
     * 由 LlmProviderService 的写方法调用；chat 模型实例由工厂池按新配置重建。
     */
    public void onConfigChanged() {
        langChain4jConfig.clearFactoryCaches();
        refresh();
        log.info("[T3] 配置变更已生效：工厂缓存已清空，下一次调用使用新配置");
    }

    // ==================== 密钥处理 ====================

    /**
     * 解密 DB 中的 key；兼容历史明文（isEncrypted=false 时原样返回——不应出现，防御性保留）
     */
    private String decryptKey(LlmProvider p) {
        String stored = p.getApiKeyEnc();
        if (stored == null || stored.isBlank()) {
            throw new IllegalStateException("模型配置 [" + p.getName() + "] 缺少 API Key，请在模型设置页补全");
        }
        return GewuCrypto.isEncrypted(stored) ? GewuCrypto.decrypt(stored) : stored;
    }

    // ---- @ConfigurationProperties 绑定用 setter（yml embedding 段兜底源）----

    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public int getDimension() { return dimension; }
    public void setDimension(int dimension) { this.dimension = dimension; }
    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
}
