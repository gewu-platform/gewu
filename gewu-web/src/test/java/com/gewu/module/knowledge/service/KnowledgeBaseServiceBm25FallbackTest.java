package com.gewu.module.knowledge.service;

import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.mapper.DocumentChunkMapper;
import com.gewu.module.knowledge.search.ChineseTokenizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.12.2 C2/R1：BM25 两阶段召回（AND 不足 → OR 补充）行为单测。
 * 通过反射调用私有 wrapper 组装路径不现实，这里直接测 searchBm25 公共入口：
 * 用 Mockito 模拟 chunkMapper，ReflectionTestUtils 注入开关。
 */
@ExtendWith(MockitoExtension.class)
class KnowledgeBaseServiceBm25FallbackTest {

    @Mock
    private DocumentChunkMapper chunkMapper;

    private KnowledgeBaseService service;

    @BeforeEach
    void setUp() {
        // V2.14.0：构造器新增 libraryMapper（第 4 位）；rerankService 为第 6 位
        service = new KnowledgeBaseService(null, chunkMapper, null, null, null, null, null, null, null);
        ReflectionTestUtils.setField(service, "bm25OrFallback", true);
    }

    private KnowledgeSearchResult hit(long chunkId) {
        KnowledgeSearchResult r = new KnowledgeSearchResult();
        r.setChunkId(chunkId);
        r.setDocumentId(1L);
        r.setContent("c" + chunkId);
        return r;
    }

    @Test
    void andSufficientSkipsOrPhase() throws Exception {
        when(chunkMapper.searchBm25(anyString(), eq(null), eq(4)))
                .thenReturn(List.of(hit(1), hit(2), hit(3), hit(4)));
        List<KnowledgeSearchResult> out = service.searchBm25("检索基线比对", null, 4);
        assertEquals(4, out.size());
        // 只调用一次（AND），无第二阶段
        verify(chunkMapper).searchBm25(anyString(), eq(null), eq(4));
    }

    @Test
    void andInsufficientTriggersOrSupplement() throws Exception {
        String andQuery = ChineseTokenizer.toTsQuery("检索基线比对");
        String orQuery = ChineseTokenizer.toTsQueryOr("检索基线比对");
        when(chunkMapper.searchBm25(eq(andQuery), eq(null), eq(4)))
                .thenReturn(List.of(hit(1)));
        when(chunkMapper.searchBm25(eq(orQuery), eq(null), eq(4)))
                .thenReturn(List.of(hit(1), hit(2), hit(3), hit(4)));
        List<KnowledgeSearchResult> out = service.searchBm25("检索基线比对", null, 4);
        assertEquals(4, out.size());
        // AND 命中排前
        assertEquals(1L, out.get(0).getChunkId());
        // OR 补充的是新 chunk
        assertTrue(out.stream().anyMatch(r -> r.getChunkId() == 2L));
        // 两次查询都发生
        verify(chunkMapper).searchBm25(eq(andQuery), eq(null), eq(4));
        verify(chunkMapper).searchBm25(eq(orQuery), eq(null), eq(4));
    }

    @Test
    void orResultsDedupedByChunkId() throws Exception {
        String andQuery = ChineseTokenizer.toTsQuery("住宿发票遗失怎么处理");
        String orQuery = ChineseTokenizer.toTsQueryOr("住宿发票遗失怎么处理");
        when(chunkMapper.searchBm25(eq(andQuery), eq(null), eq(4)))
                .thenReturn(List.of(hit(7)));
        // OR 阶段重复返回 chunk 7 + 新 chunk 8、9
        when(chunkMapper.searchBm25(eq(orQuery), eq(null), eq(4)))
                .thenReturn(List.of(hit(7), hit(8), hit(9), hit(10)));
        List<KnowledgeSearchResult> out = service.searchBm25("住宿发票遗失怎么处理", null, 4);
        // 去重后 7,8,9（limit=4 截断，实际 3 个新补充 + 1 个 AND）
        assertEquals(4, out.size());
        assertEquals(7L, out.get(0).getChunkId());
        assertEquals(out.size(), out.stream().map(KnowledgeSearchResult::getChunkId).distinct().count());
    }

    @Test
    void fallbackDisabledKeepsV2121Behavior() throws Exception {
        ReflectionTestUtils.setField(service, "bm25OrFallback", false);
        when(chunkMapper.searchBm25(anyString(), eq(null), eq(4)))
                .thenReturn(List.of(hit(1)));
        List<KnowledgeSearchResult> out = service.searchBm25("检索基线比对", null, 4);
        assertEquals(1, out.size());
        // 关闭时只有一次 AND 查询
        verify(chunkMapper).searchBm25(anyString(), eq(null), eq(4));
    }

    @Test
    void singleWordQueryNeverFallsBack() throws Exception {
        // 单 token（无 &）：AND 即 OR，不应二次查询
        when(chunkMapper.searchBm25(anyString(), eq(null), eq(4)))
                .thenReturn(List.of());
        List<KnowledgeSearchResult> out = service.searchBm25("无人机", null, 4);
        assertTrue(out.isEmpty());
        // 仅一次 AND 查询、无第二阶段（次数默认恰好 1）
        verify(chunkMapper).searchBm25(anyString(), eq(null), eq(4));
    }

    @Test
    void emptyTokenizedQueryReturnsEmptyWithoutDb() throws Exception {
        List<KnowledgeSearchResult> out = service.searchBm25("。！？", null, 4);
        assertTrue(out.isEmpty());
        verify(chunkMapper, never()).searchBm25(anyString(), eq(null), eq(4));
    }
}
