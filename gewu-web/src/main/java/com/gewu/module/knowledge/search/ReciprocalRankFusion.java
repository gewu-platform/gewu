package com.gewu.module.knowledge.search;

import com.gewu.module.knowledge.dto.KnowledgeSearchResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V2.9.0 R1 T1.2：Reciprocal Rank Fusion（倒数排名融合）
 *
 * <p>score = Σ 1/(k + rank)，rank 从 1 开始，k=60 为标准值。
 * 去重键为 chunkId，首次出现的条目（向量路优先）保留其原始元数据。</p>
 */
public final class ReciprocalRankFusion {

    /** RRF 标准常量 */
    public static final int K = 60;

    private ReciprocalRankFusion() {
    }

    /**
     * 融合两路召回结果并返回前 topK 条。
     *
     * @param vectorHits 向量检索结果（已按相似度降序）
     * @param bm25Hits   BM25 检索结果（已按相关性降序）
     * @param topK       最终返回条数，&lt;=0 时返回空列表
     */
    public static List<KnowledgeSearchResult> fuse(List<KnowledgeSearchResult> vectorHits,
                                                   List<KnowledgeSearchResult> bm25Hits,
                                                   int topK) {
        if (topK <= 0) {
            return new ArrayList<>();
        }
        Map<Long, Scored> merged = new LinkedHashMap<>();
        accumulate(vectorHits, merged);
        accumulate(bm25Hits, merged);

        List<Scored> ordered = new ArrayList<>(merged.values());
        // 分数降序；同分按 chunkId 升序保证结果稳定可复现
        ordered.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing((Scored s) -> s.result.getChunkId()));

        List<KnowledgeSearchResult> results = new ArrayList<>(Math.min(topK, ordered.size()));
        for (int i = 0; i < Math.min(topK, ordered.size()); i++) {
            results.add(ordered.get(i).result);
        }
        return results;
    }

    private static void accumulate(List<KnowledgeSearchResult> hits, Map<Long, Scored> merged) {
        if (hits == null) {
            return;
        }
        for (int i = 0; i < hits.size(); i++) {
            KnowledgeSearchResult hit = hits.get(i);
            if (hit == null || hit.getChunkId() == null) {
                continue;
            }
            double score = 1.0 / (K + i + 1);
            Scored existing = merged.get(hit.getChunkId());
            if (existing == null) {
                merged.put(hit.getChunkId(), new Scored(hit, score));
            } else {
                existing.addScore(score);
            }
        }
    }

    /** 内部聚合项：保留首次出现的结果对象，累加各路 RRF 分数 */
    private static final class Scored {
        private final KnowledgeSearchResult result;
        private double score;

        private Scored(KnowledgeSearchResult result, double score) {
            this.result = result;
            this.score = score;
        }

        private void addScore(double delta) {
            this.score += delta;
        }

        private double score() {
            return score;
        }
    }
}
