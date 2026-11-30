package com.gewu.module.knowledge.rerank;

import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.setting.entity.LlmProvider;
import com.gewu.module.setting.mapper.LlmProviderMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V2.9.0 R1 T1.3：RerankService 单测（纯逻辑，无 Spring 上下文）
 *
 * <p>Provider 用假实现模拟超时/正常打分；llm_provider 用 Mockito 返回内存配置。</p>
 */
class RerankServiceTest {

    private LlmProviderMapper mapper;
    private RerankService service;

    private KnowledgeSearchResult hit(long chunkId) {
        KnowledgeSearchResult r = new KnowledgeSearchResult();
        r.setChunkId(chunkId);
        r.setContent("内容-" + chunkId);
        return r;
    }

    @BeforeEach
    void setUp() {
        mapper = mock(LlmProviderMapper.class);
        LlmProvider provider = new LlmProvider();
        provider.setName("dashscope-rerank");
        provider.setProviderType("rerank");
        provider.setVendor("aliyun");
        provider.setBaseUrl("http://localhost:1");
        provider.setApiKeyEnc("plain-test-key");
        provider.setModelName("gte-rerank");
        provider.setIsActive(true);
        when(mapper.selectList(any())).thenReturn(List.of(provider));
    }

    @Test
    void 开关关闭时直接返回rf原序() {
        service = new RerankService(mapper, List.of(new FailingProvider()));
        // enabled 默认 false
        List<KnowledgeSearchResult> hits = List.of(hit(1), hit(2), hit(3));

        List<KnowledgeSearchResult> result = service.rerank("query", hits, 3);

        assertThat(result.stream().map(KnowledgeSearchResult::getChunkId).toList())
                .containsExactly(1L, 2L, 3L);
    }

    @Test
    void provider超时降级返回rf原序() {
        service = new RerankService(mapper, List.of(new FailingProvider()));
        service.setEnabled(true);
        List<KnowledgeSearchResult> hits = List.of(hit(1), hit(2), hit(3));

        List<KnowledgeSearchResult> result = service.rerank("query", hits, 2);

        assertThat(result.stream().map(KnowledgeSearchResult::getChunkId).toList())
                .containsExactly(1L, 2L);
        assertThat(result).allSatisfy(r -> assertThat(r.getRerankScore()).isNull());
    }

    @Test
    void provider正常返回时按分数重排并写入rerankScore() {
        service = new RerankService(mapper, List.of(new RerankProvider() {
            @Override
            public String vendor() {
                return "aliyun";
            }

            @Override
            public List<RerankItem> rerank(String query, List<String> documents, RerankCredential credential) {
                assertThat(query).isEqualTo("query");
                assertThat(documents).hasSize(3);
                assertThat(credential.apiKey()).isEqualTo("plain-test-key");
                return List.of(new RerankItem(0, 0.1), new RerankItem(2, 0.9));
            }
        }));
        service.setEnabled(true);

        List<KnowledgeSearchResult> result = service.rerank("query", List.of(hit(1), hit(2), hit(3)), 2);

        assertThat(result.stream().map(KnowledgeSearchResult::getChunkId).toList())
                .containsExactly(3L, 1L);
        assertThat(result.get(0).getRerankScore()).isEqualTo(0.9);
    }

    /** 模拟供应商不可达/超时 */
    private static final class FailingProvider implements RerankProvider {
        @Override
        public String vendor() {
            return "aliyun";
        }

        @Override
        public List<RerankItem> rerank(String query, List<String> documents, RerankCredential credential) throws Exception {
            throw new java.net.http.HttpTimeoutException("rerank timeout");
        }
    }
}
