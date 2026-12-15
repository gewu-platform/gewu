package com.gewu.module.mcp.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.17.x/M-9：MCP 健康熔断状态机单元测试。
 *
 * <p>三态：CLOSED（连续失败计数，达阈值 OPEN）→ OPEN（快速失败，冷却期后 HALF-OPEN
 * 放行探测）→ 探测成功 CLOSED / 探测失败重新 OPEN。成功重置连续计数。</p>
 */
class McpCircuitBreakerTest {

    private McpCircuitBreaker breakerWith(int threshold, long openMs) {
        McpCircuitBreaker b = new McpCircuitBreaker();
        b.failureThreshold = threshold;
        b.openMs = openMs;
        return b;
    }

    @Test
    @DisplayName("CLOSED：连续失败未达阈值仍放行")
    void underThresholdAllows() {
        McpCircuitBreaker b = breakerWith(3, 60000);
        b.recordFailure("s1");
        b.recordFailure("s2".replace("s2", "s1")); // 同 server 第二次
        assertTrue(b.allowCall("s1"), "失败 2 次 < 阈值 3，仍放行");
    }

    @Test
    @DisplayName("连续失败达阈值 → OPEN 拒绝")
    void thresholdOpens() {
        McpCircuitBreaker b = breakerWith(3, 60000);
        b.recordFailure("s1");
        b.recordFailure("s1");
        b.recordFailure("s1");
        assertFalse(b.allowCall("s1"), "连续 3 次失败应熔断");
    }

    @Test
    @DisplayName("成功重置连续计数：隔次成功不清账累计")
    void successResetsCounter() {
        McpCircuitBreaker b = breakerWith(3, 60000);
        b.recordFailure("s1");
        b.recordFailure("s1");
        b.recordSuccess("s1"); // 成功一次
        b.recordFailure("s1");
        b.recordFailure("s1");
        assertTrue(b.allowCall("s1"), "成功重置后重新计数，仅 2 次连续失败不熔断");
    }

    @Test
    @DisplayName("冷却期过后 HALF-OPEN：放行探测调用")
    void cooldownPassesToHalfOpen() throws Exception {
        McpCircuitBreaker b = breakerWith(3, 150); // 150ms 冷却，测试快
        b.recordFailure("s1");
        b.recordFailure("s1");
        b.recordFailure("s1");
        assertFalse(b.allowCall("s1"), "冷却期内拒绝");
        Thread.sleep(200);
        assertTrue(b.allowCall("s1"), "冷却期过后放行探测");
    }

    @Test
    @DisplayName("HALF-OPEN 探测成功 → CLOSED")
    void halfOpenProbeSuccessCloses() throws Exception {
        McpCircuitBreaker b = breakerWith(3, 150);
        for (int i = 0; i < 3; i++) b.recordFailure("s1");
        Thread.sleep(200);
        assertTrue(b.allowCall("s1"));
        b.recordSuccess("s1");
        assertTrue(b.allowCall("s1"), "探测成功恢复 CLOSED，后续正常放行");
        // 再失败需要重新积累到阈值（计数已清零）
        b.recordFailure("s1");
        b.recordFailure("s1");
        assertTrue(b.allowCall("s1"), "计数已清零，2 次失败不熔断");
    }

    @Test
    @DisplayName("HALF-OPEN 探测失败 → 重新 OPEN（冷却计时重置）")
    void halfOpenProbeFailureReopens() throws Exception {
        McpCircuitBreaker b = breakerWith(3, 150);
        for (int i = 0; i < 3; i++) b.recordFailure("s1");
        Thread.sleep(200);
        assertTrue(b.allowCall("s1"), "放行探测");
        b.recordFailure("s1"); // 探测失败
        assertFalse(b.allowCall("s1"), "探测失败应重新 OPEN");
    }

    @Test
    @DisplayName("多 server 状态隔离")
    void serversAreIsolated() {
        McpCircuitBreaker b = breakerWith(3, 60000);
        for (int i = 0; i < 3; i++) b.recordFailure("dead");
        assertFalse(b.allowCall("dead"));
        assertTrue(b.allowCall("healthy"), "另一 server 不受影响");
    }
}
