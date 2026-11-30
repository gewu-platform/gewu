package com.gewu.module.memory.search;

import com.gewu.module.memory.dto.MemorySearchResult;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * V2.11.0 R4 T4.2：关键词路的时间衰减因子（7 天半衰期）
 *
 * <p>score = hitCount × 0.5^(ageDays / 7)：同样命中词数的情况下，
 * updateTime 越新的条目权重越高；半衰期 7 天使「略高」保持温和，
 * 不让一条刚写的弱相关记忆压倒长期强相关记忆。纯静态逻辑，便于单测。</p>
 */
public final class MemoryRecency {

    /** 半衰期（天） */
    public static final double HALF_LIFE_DAYS = 7.0;

    private MemoryRecency() {
    }

    /** 时间衰减因子 ∈ (0, 1]；null 时间按中性 0.5 处理；未来时间按 1.0 处理 */
    public static double decay(LocalDateTime updateTime, LocalDateTime now) {
        if (updateTime == null) {
            return 0.5;
        }
        double ageDays = Duration.between(updateTime, now).toMillis() / 86_400_000.0;
        if (ageDays <= 0) {
            return 1.0;
        }
        return Math.pow(0.5, ageDays / HALF_LIFE_DAYS);
    }

    /** 衰减后得分（用于排序与断言） */
    public static double score(MemorySearchResult hit, LocalDateTime now) {
        int hits = hit.getHitCount() == null ? 1 : hit.getHitCount();
        return hits * decay(hit.getUpdateTime(), now);
    }

    /**
     * 按「命中词数 × 时间衰减」重排关键词路候选（稳定排序：同分按 updateTime 新→旧、id 大→小）。
     * 返回新列表，不改动入参。
     */
    public static List<MemorySearchResult> rankByDecay(List<MemorySearchResult> hits, LocalDateTime now) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        LocalDateTime ref = now != null ? now : LocalDateTime.now();
        List<MemorySearchResult> sorted = new ArrayList<>(hits);
        // 先按 id 降序作为最底层序，再用稳定排序叠加上层键，保证全序可复现
        sorted.sort(Comparator.comparing(MemorySearchResult::getId,
                Comparator.nullsLast(Comparator.reverseOrder())));
        sorted.sort(Comparator.comparing((MemorySearchResult h) -> h.getUpdateTime(),
                Comparator.nullsLast(Comparator.reverseOrder())));
        sorted.sort(Comparator.comparingDouble((MemorySearchResult h) -> score(h, ref)).reversed());
        return sorted;
    }
}
