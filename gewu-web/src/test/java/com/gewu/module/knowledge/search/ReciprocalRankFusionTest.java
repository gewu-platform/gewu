package com.gewu.module.knowledge.search;

import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.9.0 R1 T1.2：RRF 融合单测（纯逻辑，无 Spring 上下文）
 */
class ReciprocalRankFusionTest {

    private KnowledgeSearchResult hit(long chunkId) {
        KnowledgeSearchResult r = new KnowledgeSearchResult();
        r.setChunkId(chunkId);
        r.setContent("chunk-" + chunkId);
        return r;
    }

    @Test
    void 两路重叠条目去重并按rrf分数排序() {
        // 向量路：[1, 2]，BM25 路：[2, 3]
        // chunk2 两路命中，得分 1/62 + 1/61，应排第一；chunk1 向量第 1（1/61）第二；chunk3 BM25 第 2（1/62）第三
        List<KnowledgeSearchResult> fused = ReciprocalRankFusion.fuse(
                List.of(hit(1), hit(2)), List.of(hit(2), hit(3)), 5);

        assertThat(fused).hasSize(3);
        assertThat(fused.stream().map(KnowledgeSearchResult::getChunkId).toList())
                .containsExactly(2L, 1L, 3L);
    }

    @Test
    void 融合结果按topK截断且空路不影响另一路() {
        List<KnowledgeSearchResult> fused = ReciprocalRankFusion.fuse(
                List.of(hit(10), hit(11), hit(12)), List.of(), 2);

        assertThat(fused).hasSize(2);
        assertThat(fused.stream().map(KnowledgeSearchResult::getChunkId).toList())
                .containsExactly(10L, 11L);
    }
}
