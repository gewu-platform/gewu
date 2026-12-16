package com.gewu.module.knowledge.controller;

import com.gewu.common.GlobalExceptionHandler;
import com.gewu.module.knowledge.entity.DocumentChunk;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.service.ChunkTokenReindexService;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.knowledge.service.LibraryReEmbeddingService;
import com.gewu.module.monitor.service.UsageQuotaService;
import com.gewu.module.knowledge.service.KnowledgeLibraryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * V2.18.0/F-1.2：引用原文回查 API（getQuote 对标）——GET /api/knowledge/quote/{chunkId}。
 */
@ExtendWith(MockitoExtension.class)
class KnowledgeQuoteEndpointTest {

    @Mock
    private KnowledgeBaseService knowledgeBaseService;

    @Mock
    private ChunkTokenReindexService chunkTokenReindexService;

    @Mock
    private LibraryReEmbeddingService reEmbeddingService;

    @Mock
    private UsageQuotaService usageQuotaService;

    @Mock
    private KnowledgeLibraryService libraryService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new KnowledgeBaseController(
                        knowledgeBaseService, chunkTokenReindexService, reEmbeddingService,
                        usageQuotaService, libraryService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("quote：返回完整原文 + 所属文档信息")
    void quoteReturnsChunkAndDoc() throws Exception {
        DocumentChunk chunk = new DocumentChunk();
        chunk.setId(11L);
        chunk.setDocumentId(5L);
        chunk.setChunkIndex(2);
        chunk.setContent("完整原文片段（未被 160 字截断）……");
        when(knowledgeBaseService.getChunk(11L)).thenReturn(chunk);
        KnowledgeDocument doc = new KnowledgeDocument();
        doc.setId(5L);
        doc.setFileName("架构文档.pdf");
        when(knowledgeBaseService.getDocumentById(5L)).thenReturn(doc);

        mockMvc.perform(get("/api/knowledge/quote/11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.chunkId").value(11))
                .andExpect(jsonPath("$.data.documentId").value(5))
                .andExpect(jsonPath("$.data.docName").value("架构文档.pdf"))
                .andExpect(jsonPath("$.data.chunkIndex").value(2))
                .andExpect(jsonPath("$.data.content").value("完整原文片段（未被 160 字截断）……"));
    }

    @Test
    @DisplayName("quote：chunk 不存在 → 404")
    void quoteMissingChunk404() throws Exception {
        when(knowledgeBaseService.getChunk(999L)).thenReturn(null);
        mockMvc.perform(get("/api/knowledge/quote/999")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("quote：文档行缺失（已物理删）仍返回片段（docName=null）")
    void quoteTolerantToMissingDoc() throws Exception {
        DocumentChunk chunk = new DocumentChunk();
        chunk.setId(12L);
        chunk.setDocumentId(6L);
        chunk.setContent("孤儿片段原文");
        when(knowledgeBaseService.getChunk(12L)).thenReturn(chunk);
        when(knowledgeBaseService.getDocumentById(6L)).thenReturn(null);

        mockMvc.perform(get("/api/knowledge/quote/12"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("孤儿片段原文"))
                .andExpect(jsonPath("$.data.docName").doesNotExist());
    }
}
