package com.gewu.module.mcp.service;

import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * V2.17.x/M-9：MCP server 健康熔断（feat-03 中期项，对标 RuoYi 做法）。
 *
 * <p>语义（三态简化实现）：</p>
 * <ul>
 *   <li><b>CLOSED</b>：正常放行；连续失败计数，达阈值（默认 3）→ OPEN；成功重置计数（只数连续失败）</li>
 *   <li><b>OPEN</b>：直接拒绝（调用方返回熔断提示，不再真实调用）；冷却期（默认 5 分钟）后 → HALF-OPEN</li>
   *   <li><b>HALF-OPEN</b>：放行一次探测调用——成功 → CLOSED；失败 → 重新 OPEN 并重置冷却计时</li>
 * </ul>
 *
 * <p>「失败」定义：executeTool 抛异常（连接断/超时/5xx）——工具业务错误以正常文本返回，
 * 不计入熔断。桥接工具保持注册（模型可见），OPEN 期调用快速失败并收到明确的熔断文案，
 * 不做注销（注销会让模型失去工具可见性，恢复后还得重建——fail-fast 文案更友好）。</p>
 */
@Slf4j
public class McpCircuitBreaker {

    /** 连续失败阈值（默认 3）——测试可覆写 */
    int failureThreshold = 3;

    /** OPEN 冷却期毫秒（默认 5 分钟）——测试可覆写 */
    long openMs = 5 * 60 * 1000L;

    private static class State {
        final AtomicInteger consecutiveFailures = new AtomicInteger(0);
        /** OPEN 时刻（0=CLOSED）；>0 且在冷却期内 = OPEN，过期 = HALF-OPEN */
        final AtomicLong openedAt = new AtomicLong(0);
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();

    /**
     * 是否放行本次调用。HALF-OPEN（冷却期已过）返回 true 放行探测。
     */
    public boolean allowCall(String serverName) {
        State s = states.computeIfAbsent(serverName, k -> new State());
        long openedAt = s.openedAt.get();
        if (openedAt == 0) {
            return true; // CLOSED
        }
        if (System.currentTimeMillis() - openedAt >= openMs) {
            log.info("[MCP 熔断] {} 冷却期已过，放行探测调用（HALF-OPEN）", serverName);
            return true;
        }
        log.warn("[MCP 熔断] {} 熔断中（剩余 {}ms），调用快速失败", serverName,
                openedAt + openMs - System.currentTimeMillis());
        return false;
    }

    /** 调用成功：计数清零，若处于 OPEN/HALF-OPEN 则闭合 */
    public void recordSuccess(String serverName) {
        State s = states.computeIfAbsent(serverName, k -> new State());
        s.consecutiveFailures.set(0);
        if (s.openedAt.get() != 0) {
            log.info("[MCP 熔断] {} 探测成功，恢复 CLOSED", serverName);
            s.openedAt.set(0);
        }
    }

    /** 调用失败：连续计数 +1；达阈值或 HALF-OPEN 探测失败 → OPEN（重置冷却计时） */
    public void recordFailure(String serverName) {
        State s = states.computeIfAbsent(serverName, k -> new State());
        int n = s.consecutiveFailures.incrementAndGet();
        boolean wasOpen = s.openedAt.get() != 0;
        if (n >= failureThreshold || wasOpen) {
            if (s.openedAt.get() == 0) {
                log.warn("[MCP 熔断] {} 连续失败 {} 次，进入 OPEN（冷却 {}ms）", serverName, n, openMs);
            } else {
                log.warn("[MCP 熔断] {} HALF-OPEN 探测失败，重新 OPEN", serverName);
            }
            s.openedAt.set(System.currentTimeMillis());
        }
    }
}
