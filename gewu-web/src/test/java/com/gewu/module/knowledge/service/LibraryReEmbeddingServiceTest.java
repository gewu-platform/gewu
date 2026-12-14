package com.gewu.module.knowledge.service;

import com.gewu.module.knowledge.entity.DocumentChunk;
import com.gewu.module.knowledge.entity.DocumentChunkVector;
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
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.15.0 R4/T4.2：重嵌入断点续跑单测（reEmbedDocument 幂等分支，直调私有方法）。
 *
 * <p>断点依据 = model_id 行级标记：文档内全部 chunk 已有目标模型向量行 → 跳过；
 * 否则清旧向量行、重嵌入、写新向量行。中断后重跑自动从失败文档续起。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LibraryReEmbeddingServiceTest {

    @Mock
    private KnowledgeLibraryMapper libraryMapper;
    @Mock
    private KnowledgeDocumentMapper documentMapper;
    @Mock
    private DocumentChunkMapper chunkMapper;
    @Mock
    private DocumentChunkVectorMapper vectorMapper;
    @Mock
    private ModelProviderService modelProviderService;
    @Mock
    private EmbeddingModel embeddingModel;

    private LibraryReEmbeddingService service;

    @BeforeEach
    void setUp() {
        service = new LibraryReEmbeddingService(libraryMapper, documentMapper,
                chunkMapper, vectorMapper, modelProviderService,
                org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class));
        // 目标模型输出 1024 维向量
        Response<Embedding> resp = Response.from(new Embedding(new float[1024]));
        lenient().when(embeddingModel.embedAll(anyList()))
                .thenReturn(Response.from(List.of(
                        new Embedding(new float[1024]), new Embedding(new float[1024]))));
        lenient().when(modelProviderService.resolveEmbeddingModelForLibrary(any()))
                .thenReturn(embeddingModel);
        KnowledgeLibrary lib = new KnowledgeLibrary();
        lib.setId("kb-1");
        lib.setEmbeddingProviderId(7L);
        lenient().when(libraryMapper.selectById("kb-1")).thenReturn(lib);
    }

    private DocumentChunk chunk(long id) {
        DocumentChunk c = new DocumentChunk();
        c.setId(id);
        c.setContent("内容" + id);
        return c;
    }

    private KnowledgeDocument doc(long id) {
        KnowledgeDocument d = new KnowledgeDocument();
        d.setId(id);
        d.setKbId("kb-1");
        return d;
    }

    /** 直调私有 reEmbedDocument（同步验证幂等分支，不起异步链） */
    private void invokeReEmbedDocument(KnowledgeDocument doc, String targetModelId) throws Exception {
        Method m = LibraryReEmbeddingService.class.getDeclaredMethod("reEmbedDocument",
                KnowledgeDocument.class, String.class);
        m.setAccessible(true);
        m.invoke(service, doc, targetModelId);
    }

    @Test
    void 断点续跑_全chunk已有目标模型向量_幂等跳过() throws Exception {
        DocumentChunk c1 = chunk(1L);
        DocumentChunk c2 = chunk(2L);
        when(chunkMapper.selectByDocumentId(10L)).thenReturn(List.of(c1, c2));
        // 全部 chunk 已有目标模型向量行 → 幂等跳过
        when(vectorMapper.selectCount(any())).thenReturn(2L);

        invokeReEmbedDocument(doc(10L), "provider:7");

        verify(vectorMapper, never()).deleteByDocumentId(10L);
        verify(vectorMapper, never()).insertVector(any(DocumentChunkVector.class));
    }

    @Test
    void 断点续跑_部分chunk缺新向量_先写新后清旧() throws Exception {
        DocumentChunk c1 = chunk(1L);
        DocumentChunk c2 = chunk(2L);
        when(chunkMapper.selectByDocumentId(10L)).thenReturn(List.of(c1, c2));
        // 仅 1 个 chunk 有新向量（上次中断点）→ 继续跑
        when(vectorMapper.selectCount(any())).thenReturn(1L);
        // 文档内按模型统计：旧模型 + 目标模型
        when(vectorMapper.countByDocument(10L)).thenReturn(List.of(
                java.util.Map.of("model_id", "legacy-global"),
                java.util.Map.of("model_id", "provider:7")));

        invokeReEmbedDocument(doc(10L), "provider:7");

        // 先写新（2 条）再清旧（仅旧模型行，保留目标模型行）——T2.4 承诺：重嵌入期间旧向量可检索
        verify(vectorMapper, org.mockito.Mockito.times(2)).insertVector(any(DocumentChunkVector.class));
        verify(vectorMapper).deleteByDocumentAndModel(10L, "legacy-global");
        verify(vectorMapper, never()).deleteByDocumentAndModel(10L, "provider:7");
        // 顺序断言：insert 先于 delete
        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(vectorMapper);
        inOrder.verify(vectorMapper, org.mockito.Mockito.times(2)).insertVector(any(DocumentChunkVector.class));
        inOrder.verify(vectorMapper).deleteByDocumentAndModel(10L, "legacy-global");
    }

    @Test
    void 重嵌入向量行携带library与model标记() throws Exception {
        DocumentChunk c1 = chunk(1L);
        when(chunkMapper.selectByDocumentId(10L)).thenReturn(List.of(c1));
        when(vectorMapper.selectCount(any())).thenReturn(0L);

        invokeReEmbedDocument(doc(10L), "provider:7");

        org.mockito.ArgumentCaptor<DocumentChunkVector> captor =
                org.mockito.ArgumentCaptor.forClass(DocumentChunkVector.class);
        verify(vectorMapper).insertVector(captor.capture());
        assertThat(captor.getValue().getChunkId()).isEqualTo(1L);
        assertThat(captor.getValue().getLibraryId()).isEqualTo("kb-1");
        assertThat(captor.getValue().getModelId()).isEqualTo("provider:7");
        assertThat(captor.getValue().getDimension()).isEqualTo(1024);
        assertThat(captor.getValue().getEmbedding()).startsWith("[").endsWith("]");
    }
}
