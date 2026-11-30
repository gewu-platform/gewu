package com.gewu.module.memory.search;

import com.gewu.module.memory.dto.MemorySearchResult;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.11.0 R4 T4.2：关键词路时间衰减排序单测（纯逻辑，无 Spring / DB）
 */
class MemoryRecencyTest {

    private MemorySearchResult hit(long id, int hitCount, LocalDateTime updateTime) {
        MemorySearchResult r = new MemorySearchResult();
        r.setId(id);
        r.setContent("记忆-" + id);
        r.setCategory("fact");
        r.setHitCount(hitCount);
        r.setUpdateTime(updateTime);
        return r;
    }

    @Test
    void 同命中数时新条目排在旧条目前() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 30, 12, 0);
        MemorySearchResult oldHit = hit(1L, 1, now.minusDays(30));
        MemorySearchResult newHit = hit(2L, 1, now.minusDays(1));

        List<MemorySearchResult> ranked = MemoryRecency.rankByDecay(List.of(oldHit, newHit), now);

        assertThat(ranked).extracting(MemorySearchResult::getId).containsExactly(2L, 1L);
        assertThat(MemoryRecency.decay(now.minusDays(1), now))
                .isGreaterThan(MemoryRecency.decay(now.minusDays(30), now));
    }

    @Test
    void 半衰期规则与空时间中性值() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 30, 12, 0);
        // 7 天恰好半衰
        assertThat(MemoryRecency.decay(now.minusDays(7), now)).isEqualTo(0.5, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(MemoryRecency.decay(now, now)).isEqualTo(1.0);
        assertThat(MemoryRecency.decay(now.plusDays(1), now)).isEqualTo(1.0);
        assertThat(MemoryRecency.decay(null, now)).isEqualTo(0.5);
    }

    @Test
    void 命中词数权重仍高于时间衰减() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 30, 12, 0);
        MemorySearchResult twoHits = hit(1L, 2, now.minusDays(1));   // 2 × ~0.9 = ~1.8
        MemorySearchResult oneHit = hit(2L, 1, now);                 // 1 × 1.0 = 1.0

        List<MemorySearchResult> ranked = MemoryRecency.rankByDecay(List.of(oneHit, twoHits), now);

        assertThat(ranked).extracting(MemorySearchResult::getId).containsExactly(1L, 2L);
    }
}
