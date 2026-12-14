package com.gewu.module.setting.service;

import com.gewu.client.EmbeddingModelConfig;
import com.gewu.client.LangChain4jConfig;
import com.gewu.module.setting.config.ProviderSeedConfig;
import com.gewu.module.setting.entity.LlmProvider;
import com.gewu.module.setting.mapper.LlmProviderMapper;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.15.0 R2/T2.2：按库解析向量模型三分支单测。
 *
 * <p>① 库未配置（providerId=null）→ 全局默认（getEmbeddingModel 同实例）；
 * ② 库配置有效 embedding 供应商 → 该供应商专属实例（按 providerId 缓存，配置版本失效重建）；
 * ③ 库配置的供应商不存在/类型不符 → null（写入侧降级 bm25-only / 检索侧降级空集）。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LibraryEmbeddingModelResolutionTest {

    @Mock
    private LlmProviderMapper providerMapper;
    @Mock
    private LangChain4jConfig langChain4jConfig;
    @Mock
    private ProviderSeedConfig.SeedProps seedProps;

    private ModelProviderService service;
    private EmbeddingModel globalModel;

    @BeforeEach
    void setUp() {
        EmbeddingModelConfig embeddingConfig = new EmbeddingModelConfig();
        embeddingConfig.setBaseUrl("https://default.example/v1");
        embeddingConfig.setApiKey("test-key");
        embeddingConfig.setModel("default-model");
        embeddingConfig.setDimension(1024);
        service = new ModelProviderService(providerMapper, langChain4jConfig, embeddingConfig, seedProps);
        globalModel = org.mockito.Mockito.mock(EmbeddingModel.class);
        // 把全局默认实例塞进缓存（避免测试真去建 HTTP 客户端）
        ReflectionTestUtils.setField(service, "cachedEmbeddingModel", globalModel);
        ReflectionTestUtils.setField(service, "cachedAtVersion",
                ReflectionTestUtils.getField(service, "embeddingConfigVersion") == null
                        ? -1L : ((java.util.concurrent.atomic.AtomicLong)
                        ReflectionTestUtils.getField(service, "embeddingConfigVersion")).get());
    }

    private LlmProvider provider(long id, String type) {
        LlmProvider p = new LlmProvider();
        p.setId(id);
        p.setName("provider-" + id);
        p.setProviderType(type);
        p.setBaseUrl("https://provider.example/v1");
        // 明文 key（isEncrypted=false 原样返回，测试免 GEWU_ENCRYPT_KEY 依赖）
        p.setApiKeyEnc("plain-test-key");
        p.setModelName("model-" + id);
        // V2.17.2/B7：停用供应商视同失效——默认构造为激活态
        p.setIsActive(true);
        return p;
    }

    @Test
    void 未配置库级模型_返回全局默认实例() {
        EmbeddingModel resolved = service.resolveEmbeddingModelForLibrary(null);

        assertThat(resolved).isSameAs(globalModel);
    }

    @Test
    void 库配置有效embedding供应商_返回专属实例且按provider缓存() {
        // 注意：专属实例是真实 OpenAiEmbeddingModel（构造器不发网络请求），
        // 仅验证解析路径与缓存命中，不做 embed 调用（避免外呼）。
        when(providerMapper.selectById(7L)).thenReturn(provider(7L, "embedding"));

        EmbeddingModel first = service.resolveEmbeddingModelForLibrary(7L);
        EmbeddingModel second = service.resolveEmbeddingModelForLibrary(7L);

        assertThat(first).isNotNull().isNotSameAs(globalModel);
        assertThat(second).isSameAs(first);
        verify(providerMapper).selectById(7L); // 第二次命中缓存，不再查库
    }

    @Test
    void 库级缓存版本独立_不污染全局缓存() {
        // 回归：库级解析构建实例后，全局缓存的 cachedAtVersion 不得被改写
        // （否则全局模型不会随配置刷新重建，沿用旧配置——复用 bug）
        long globalVersionBefore = (Long) ReflectionTestUtils.getField(service, "cachedAtVersion");
        when(providerMapper.selectById(7L)).thenReturn(provider(7L, "embedding"));

        service.resolveEmbeddingModelForLibrary(7L);

        assertThat(ReflectionTestUtils.getField(service, "cachedAtVersion"))
                .isEqualTo(globalVersionBefore);
        assertThat(service.resolveEmbeddingModelForLibrary(null)).isSameAs(globalModel);
    }

    @Test
    void 库配置供应商不存在或类型不符_返回null降级() {
        // ① 供应商不存在（被删除）
        when(providerMapper.selectById(99L)).thenReturn(null);
        assertThat(service.resolveEmbeddingModelForLibrary(99L)).isNull();
        // ② 供应商存在但类型不是 embedding（T4.1 模型失效）
        when(providerMapper.selectById(100L)).thenReturn(provider(100L, "chat"));
        assertThat(service.resolveEmbeddingModelForLibrary(100L)).isNull();
    }
}
