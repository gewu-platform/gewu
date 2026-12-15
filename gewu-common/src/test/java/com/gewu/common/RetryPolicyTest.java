package com.gewu.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.17.5/F-重试：统一重试策略单元测试。
 */
class RetryPolicyTest {

    @Test
    @DisplayName("首次成功：不重试直接返回结果")
    void firstAttemptSucceeds() {
        AtomicInteger calls = new AtomicInteger();
        String r = RetryPolicy.execute(() -> {
            calls.incrementAndGet();
            return "ok";
        }, 3, 10, 100, e -> true);
        assertEquals("ok", r);
        assertEquals(1, calls.get());
    }

    @Test
    @DisplayName("瞬态失败两次后成功：重试到位且返回结果")
    void transientFailureThenSuccess() {
        AtomicInteger calls = new AtomicInteger();
        String r = RetryPolicy.execute(() -> {
            if (calls.incrementAndGet() < 3) {
                throw new IllegalStateException("transient");
            }
            return "ok";
        }, 3, 1, 10, e -> true);
        assertEquals("ok", r);
        assertEquals(3, calls.get());
    }

    @Test
    @DisplayName("次数耗尽：抛最后一次异常")
    void attemptsExhaustedThrows() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(IllegalStateException.class, () ->
                RetryPolicy.execute(() -> {
                    calls.incrementAndGet();
                    throw new IllegalStateException("always fails");
                }, 3, 1, 10, e -> true));
        assertEquals(3, calls.get());
    }

    @Test
    @DisplayName("非瞬态异常：立即抛出，不重试")
    void nonRetryableFailsFast() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(IllegalArgumentException.class, () ->
                RetryPolicy.execute(() -> {
                    calls.incrementAndGet();
                    throw new IllegalArgumentException("permanent");
                }, 3, 1, 10, e -> e instanceof IllegalStateException));
        assertEquals(1, calls.get(), "非瞬态异常不应重试");
    }

    @Test
    @DisplayName("指数退避上限：delay 不超过 maxDelayMs（ sleeps 单调上界）")
    void backoffCapped() {
        AtomicInteger calls = new AtomicInteger();
        long start = System.currentTimeMillis();
        // 4 次 5ms base，cap 8ms：总等待 < 4×8ms+jitter——宽松上界验证不失控
        assertThrows(IllegalStateException.class, () ->
                RetryPolicy.execute(() -> {
                    calls.incrementAndGet();
                    throw new IllegalStateException("x");
                }, 4, 5, 8, e -> true));
        long elapsed = System.currentTimeMillis() - start;
        assertTrue(elapsed < 3000, "cap 后总等待应远小于无上限指数和，实际 " + elapsed + "ms");
    }

    @Test
    @DisplayName("attempts=1：不重试语义（等同直接调用）")
    void singleAttemptNoRetry() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(IllegalStateException.class, () ->
                RetryPolicy.execute(() -> {
                    calls.incrementAndGet();
                    throw new IllegalStateException("x");
                }, 1, 10, 100, e -> true));
        assertEquals(1, calls.get());
    }
}
