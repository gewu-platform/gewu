package com.gewu.module.schedule.service;

import com.gewu.module.schedule.service.QuietDeliveryPolicy.Decision;
import com.gewu.module.schedule.service.QuietDeliveryPolicy.Priority;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SC3 静默投递单测（V2.23.0）：跨午夜窗口 + urgent 直投 + 窗口结束计算。
 */
class QuietDeliveryPolicyTest {

    private final QuietDeliveryPolicy policy = new QuietDeliveryPolicy();

    @Test
    void quietWindowDefersNormal() {
        // 23:30 在静默窗口
        assertThat(policy.decide(Priority.NORMAL, LocalDateTime.of(2026, 12, 25, 23, 30)))
                .isEqualTo(Decision.DEFERRED);
        // 03:00 在静默窗口（跨午夜）
        assertThat(policy.decide(Priority.NORMAL, LocalDateTime.of(2026, 12, 25, 3, 0)))
                .isEqualTo(Decision.DEFERRED);
    }

    @Test
    void daytimeDeliversNow() {
        assertThat(policy.decide(Priority.NORMAL, LocalDateTime.of(2026, 12, 25, 12, 0)))
                .isEqualTo(Decision.NOW);
        assertThat(policy.decide(Priority.NORMAL, LocalDateTime.of(2026, 12, 25, 8, 0)))
                .isEqualTo(Decision.NOW);
    }

    @Test
    void urgentBypassesQuietWindow() {
        assertThat(policy.decide(Priority.URGENT, LocalDateTime.of(2026, 12, 25, 23, 30)))
                .isEqualTo(Decision.NOW);
    }

    @Test
    void quietEndsAtNextMorning() {
        // 23:30 → 次日 08:00
        assertThat(policy.quietEndsAt(LocalDateTime.of(2026, 12, 25, 23, 30)))
                .isEqualTo(LocalDateTime.of(2026, 12, 26, 8, 0));
        // 03:00 → 当日 08:00
        assertThat(policy.quietEndsAt(LocalDateTime.of(2026, 12, 25, 3, 0)))
                .isEqualTo(LocalDateTime.of(2026, 12, 25, 8, 0));
    }
}
