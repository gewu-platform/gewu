package com.gewu.module.knowledge.service;

import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.entity.KnowledgeLibrary;
import com.gewu.module.knowledge.mapper.DocumentChunkMapper;
import com.gewu.module.knowledge.mapper.DocumentChunkVectorMapper;
import com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper;
import com.gewu.module.knowledge.mapper.KnowledgeLibraryMapper;
import com.gewu.module.setting.service.ModelProviderService;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import static org.mockito.Mockito.mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.15.0 R3/R4：向量分组检索与库级模型防御单测。
 *
 * <ul>
 *   <li>T2.2 按库解析模型三分支：库配置有效 → 库的供应商；未配置 → 全局默认；配置失效 → null（降级）</li>
 *   <li>T3.1 分组检索：分组键 = 向量模型；SQL 显式携带 dimension + model_id 谓词（T1.3 红线）</li>
 *   <li>T4.1 模型失效：该组向量路空集、不抛异常（BM25 照常由调用方兜底）</li>
 *   <li>T4.3 维度前置拦截：库内现存维度 ≠ 目标模型输出维度 → 拦截</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class HybridSearchGroupingTest {

    @Mock
    private ModelProviderService modelProviderService;
    @Mock
    private DocumentChunkMapper chunkMapper;
    @Mock
    private KnowledgeIndexingService indexingService;
    @Mock
    private KnowledgeLibraryMapper libraryMapper;
    @Mock
    private com.gewu.infrastructure.storage.FileStorage fileStorage;
    @Mock
    private com.gewu.module.knowledge.rerank.RerankService rerankService;
    @Mock
    private DocumentChunkVectorMapper vectorMapper;
    @Mock
    private EmbeddingModel globalEmbeddingModel;
    @Mock
    private EmbeddingModel libraryEmbeddingModel;

    private KnowledgeBaseService service;

    @BeforeEach
    void setUp() throws Exception {
        // 构造器字段序：modelProviderService/chunkMapper/indexingService/libraryMapper/
        // vectorMapper(V2.15.0 新增)/fileStorage/rerankService
        service = new KnowledgeBaseService(modelProviderService, chunkMapper, indexingService,
                libraryMapper, mock(com.gewu.module.monitor.service.UsageQuotaService.class),
                mock(com.gewu.module.knowledge.service.KnowledgeLibraryAclService.class), vectorMapper, fileStorage, rerankService);
        ReflectionTestUtils.setField(service, "similarityThreshold", 0.3);
        ReflectionTestUtils.setField(service, "bm25OrFallback", true);

        // 全局默认模型 embed 探针（维度 1024）
        Response<Embedding> globalResp = Response.from(new Embedding(new float[1024]));
        lenient().when(globalEmbeddingModel.embed(anyString())).thenReturn(globalResp);
        // 库级模型 embed 探针（维度 768，模拟不同模型维度）
        Response<Embedding> libResp = Response.from(new Embedding(new float[768]));
        lenient().when(libraryEmbeddingModel.embed(anyString())).thenReturn(libResp);
        // BM25 路不打桩到具体返回——分组测试只关心向量路；空 tsQuery 直接短路
        lenient().when(chunkMapper.searchBm25InLibraries(anyString(), anyList(), anyInt()))
                .thenReturn(new java.util.ArrayList<>());
        lenient().when(rerankService.rerank(anyString(), anyList(), anyInt()))
                .thenAnswer(inv -> inv.getArgument(1));
    }

    private KnowledgeLibrary lib(String id, Long providerId) {
        KnowledgeLibrary l = new KnowledgeLibrary();
        l.setId(id);
        l.setEmbeddingProviderId(providerId);
        return l;
    }

    private KnowledgeSearchResult hit(long chunkId) {
        KnowledgeSearchResult r = new KnowledgeSearchResult();
        r.setChunkId(chunkId);
        r.setSimilarity(0.9);
        return r;
    }

    @Test
    void 分组_同模型多库只embed一次_合并命中() {
        // A/B 两库同绑 provider 7 → 同组，query 只 embed 一次
        when(libraryMapper.selectById("kb-a")).thenReturn(lib("kb-a", 7L));
        when(libraryMapper.selectById("kb-b")).thenReturn(lib("kb-b", 7L));
        when(modelProviderService.resolveEmbeddingModelForLibrary(7L)).thenReturn(libraryEmbeddingModel);
        when(vectorMapper.selectDistinctDimensions("kb-a")).thenReturn(List.of(768));
        when(vectorMapper.selectDistinctDimensions("kb-b")).thenReturn(List.of(768));
        when(vectorMapper.searchSimilarInLibraries(anyString(), anyList(), eq(768), anyList(),
                anyDouble(), anyInt(), any()))
                .thenReturn(List.of(hit(1L), hit(2L), hit(3L)));

        List<KnowledgeSearchResult> result = service.hybridSearchInLibraries(
                "查询", List.of("kb-a", "kb-b"), 5, null);

        // T3.2 红线：同模型只 embed 一次
        verify(libraryEmbeddingModel, times(1)).embed(anyString());
        // T1.3 红线：SQL 显式携带 dimension=768 谓词（同模型两库合为一组，一次联合查询）
        org.mockito.ArgumentCaptor<List<String>> kbCaptor =
                org.mockito.ArgumentCaptor.forClass((Class) List.class);
        verify(vectorMapper, times(1)).searchSimilarInLibraries(anyString(), kbCaptor.capture(),
                eq(768), anyList(), anyDouble(), anyInt(), any());
        assertThat(kbCaptor.getValue()).containsExactlyInAnyOrder("kb-a", "kb-b");
        assertThat(result).hasSize(3);
    }

    @Test
    void 分组_异模型各自embed_谓词携带各自维度() {
        // A 库绑 provider 7（768 维）、B 库走全局默认（1024 维）
        when(libraryMapper.selectById("kb-a")).thenReturn(lib("kb-a", 7L));
        when(libraryMapper.selectById("kb-b")).thenReturn(lib("kb-b", null));
        when(modelProviderService.resolveEmbeddingModelForLibrary(7L)).thenReturn(libraryEmbeddingModel);
        when(modelProviderService.resolveEmbeddingModelForLibrary(null)).thenReturn(globalEmbeddingModel);
        when(vectorMapper.selectDistinctDimensions("kb-a")).thenReturn(List.of(768));
        when(vectorMapper.selectDistinctDimensions("kb-b")).thenReturn(List.of(1024));

        service.hybridSearchInLibraries("查询", List.of("kb-a", "kb-b"), 5, null);

        // 各组各 embed 一次（共 2 次 = 去重后的模型数）
        verify(libraryEmbeddingModel, times(1)).embed(anyString());
        verify(globalEmbeddingModel, times(1)).embed(anyString());
        verify(vectorMapper).searchSimilarInLibraries(anyString(), anyList(),
                eq(768), anyList(), anyDouble(), anyInt(), any());
        verify(vectorMapper).searchSimilarInLibraries(anyString(), anyList(),
                eq(1024), anyList(), anyDouble(), anyInt(), any());
    }

    @Test
    void 全局默认组_接纳迁移存量legacy向量() {
        // 未绑定库级模型的库 → 全局默认组须同时查 global-default 与 legacy-global（V16 迁移存量），
        // 否则旧向量静默不可召回
        when(libraryMapper.selectById("kb-b")).thenReturn(lib("kb-b", null));
        when(modelProviderService.resolveEmbeddingModelForLibrary(null)).thenReturn(globalEmbeddingModel);
        when(vectorMapper.selectDistinctDimensions("kb-b")).thenReturn(List.of(1024));

        service.hybridSearchInLibraries("查询", List.of("kb-b"), 5, null);

        org.mockito.ArgumentCaptor<List<String>> modelCaptor =
                org.mockito.ArgumentCaptor.forClass((Class) List.class);
        verify(vectorMapper).searchSimilarInLibraries(anyString(), anyList(),
                eq(1024), modelCaptor.capture(), anyDouble(), anyInt(), any());
        assertThat(modelCaptor.getValue())
                .containsExactlyInAnyOrder("global-default", "legacy-global");
    }

    @Test
    void 分组_库级模型失效_该组降级空集不抛异常() {
        // T4.1：库绑定的供应商失效（resolve 返回 null）→ 该组向量路空集，整体正常返回
        when(libraryMapper.selectById("kb-a")).thenReturn(lib("kb-a", 99L));
        when(modelProviderService.resolveEmbeddingModelForLibrary(99L)).thenReturn(null);

        List<KnowledgeSearchResult> result = service.hybridSearchInLibraries(
                "查询", List.of("kb-a"), 5, null);

        assertThat(result).isEmpty();
        verify(libraryEmbeddingModel, never()).embed(anyString());
    }

    @Test
    void 分组_空库列表_直接空集不查库() {
        List<KnowledgeSearchResult> result = service.hybridSearchInLibraries(
                "查询", List.of(), 5, null);

        assertThat(result).isEmpty();
        verify(libraryMapper, never()).selectById(anyString());
    }

    @Test
    void 单文档检索_按文档所属库走新向量表_非1024维可召回() throws Exception {
        // V2.15.0 关键回归：非 1024 维模型的库，文档级检索（Agent 纯文档绑定）必须走新向量表
        // （旧 document_chunk.embedding 列此时为空，旧路径会静默漏召回）
        KnowledgeDocument doc = new KnowledgeDocument();
        doc.setId(42L);
        doc.setKbId("kb-a");
        // ServiceImpl.getById 依赖 baseMapper：反射注入 documentMapper mock
        com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper documentMapper =
                org.mockito.Mockito.mock(com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper.class);
        when(documentMapper.selectById(42L)).thenReturn(doc);
        ReflectionTestUtils.setField(service, "baseMapper", documentMapper);

        when(libraryMapper.selectById("kb-a")).thenReturn(lib("kb-a", 7L));
        when(modelProviderService.resolveEmbeddingModelForLibrary(7L)).thenReturn(libraryEmbeddingModel);
        when(vectorMapper.selectDistinctDimensions("kb-a")).thenReturn(List.of(768));
        when(vectorMapper.searchSimilarInDocument(anyString(), eq(42L), eq(768), anyList(),
                anyDouble(), anyInt(), any())).thenReturn(List.of(hit(9L)));

        List<KnowledgeSearchResult> result = service.hybridSearchWithThreshold(
                "查询", 42L, 5, 0.5);

        assertThat(result).contains(hit(9L));
        verify(libraryEmbeddingModel, times(1)).embed(anyString());
        verify(vectorMapper).searchSimilarInDocument(anyString(), eq(42L), eq(768), anyList(),
                anyDouble(), anyInt(), any());
    }

    @Test
    void 维度前置拦截_库内维度与目标模型输出不一致_拦截() throws Exception {
        // T4.3：直接测 LibraryReEmbeddingService 的 precheck（独立构造，避免拉起整条异步链）
        LibraryReEmbeddingService reService = new LibraryReEmbeddingService(
                libraryMapper, org.mockito.Mockito.mock(KnowledgeDocumentMapper.class),
                chunkMapper, vectorMapper, modelProviderService,
                org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class));
        when(libraryMapper.selectById("kb-a")).thenReturn(lib("kb-a", 7L));
        // 目标模型 provider:7 已有 1024 维向量，但当前模型输出 768 维 → 维度漂移拦截
        when(vectorMapper.selectDistinctDimensionsByModel("kb-a", "provider:7")).thenReturn(List.of(1024));
        when(modelProviderService.resolveEmbeddingModelForLibrary(7L)).thenReturn(libraryEmbeddingModel);

        String violation = reService.precheckDimensionMismatch("kb-a");

        assertThat(violation).contains("维度失配拦截").contains("1024").contains("768");
    }

    @Test
    void 维度前置拦截_换模型维度不同不拦截() {
        // 换模型场景：旧模型 1024 维、目标模型 768 维——旧向量的维度差异是正常场景，不应拦截
        LibraryReEmbeddingService reService = new LibraryReEmbeddingService(
                libraryMapper, org.mockito.Mockito.mock(KnowledgeDocumentMapper.class),
                chunkMapper, vectorMapper, modelProviderService,
                org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class));
        when(libraryMapper.selectById("kb-a")).thenReturn(lib("kb-a", 7L));
        when(vectorMapper.selectDistinctDimensionsByModel("kb-a", "provider:7")).thenReturn(List.of());
        when(modelProviderService.resolveEmbeddingModelForLibrary(7L)).thenReturn(libraryEmbeddingModel);

        assertThat(reService.precheckDimensionMismatch("kb-a")).isNull();
    }

    @Test
    void 维度前置拦截_空库不拦截_全局默认库不拦截() {
        LibraryReEmbeddingService reService = new LibraryReEmbeddingService(
                libraryMapper, org.mockito.Mockito.mock(KnowledgeDocumentMapper.class),
                chunkMapper, vectorMapper, modelProviderService,
                org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class));
        // 空库：目标模型无向量 → 无失配可言
        when(libraryMapper.selectById("kb-empty")).thenReturn(lib("kb-empty", 7L));
        when(vectorMapper.selectDistinctDimensionsByModel("kb-empty", "provider:7")).thenReturn(List.of());
        assertThat(reService.precheckDimensionMismatch("kb-empty")).isNull();
        // 未绑定库级模型：全局默认语义，无失配拦截
        when(libraryMapper.selectById("kb-global")).thenReturn(lib("kb-global", null));
        assertThat(reService.precheckDimensionMismatch("kb-global")).isNull();
    }
}
