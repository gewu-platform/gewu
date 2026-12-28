package com.gewu.module.agent.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * V2.24.0 R4：模型级故障转移（对齐 openclaw model-failover 第二级——模型回退链）。
 *
 * <p>组成：</p>
 * <ul>
 *   <li><b>429 闸门</b>：per-model 进程内冷却表——429/超载错误把模型压入冷却（解析 Retry-After，
 *       缺省指数退避 30s 起步）；闸门期内请求该模型直接跳链下一模型，不发请求。
 *       超长 wait（&gt;{@link #FAIL_FAST_MS}）不进冷却，直接 fail-fast 让用户看到恢复时间。</li>
 *   <li><b>fallback 执行</b>：{@link #classify(Throwable)} 把 LLM 异常分为
 *       TRANSIENT（可沿链切换：429/5xx/超时/连接类）与 FATAL（鉴权/参数类，不重试直接报）。</li>
 *   <li><b>auto fallback 状态机</b>：{@link #recordFallback} 记录 original→fallback；
 *       {@link #shouldReprobe} 判定后续请求是否需要探测原模型；恢复切回由调用方执行并公告（每次状态变化一次）。</li>
 * </ul>
 */
@Slf4j
@Service
public class ModelFailoverService {

    /** 单次冷却上限：超过则 fail-fast（对齐 openclaw maxRetryDelayMs 语义） */
    private static final long FAIL_FAST_MS = 60_000L;
    /** 无 Retry-After 时的缺省冷却 */
    private static final long DEFAULT_COOLDOWN_MS = 30_000L;
    /** fallback 链最大尝试深度（防循环） */
    private static final int MAX_ATTEMPTS = 5;

    /** per-model 冷却表：modelId → 冷却截止 epoch ms */
    private final ConcurrentHashMap<String, Long> cooldownUntil = new ConcurrentHashMap<>();

    /** auto fallback 状态：key = sessionId（M3 轻量版单会话维度） */
    public record FallbackState(String originalModel, String fallbackModel, boolean announced) {}
    private final ConcurrentHashMap<String, FallbackState> fallbackState = new ConcurrentHashMap<>();

    /** 错误分类 */
    public enum ErrorClass { TRANSIENT, FATAL }

    /**
     * 异常分类：连接/超时/429/5xx → TRANSIENT（沿链重试）；鉴权/参数/内容策略 → FATAL。
     */
    public ErrorClass classify(Throwable error) {
        String msg = String.valueOf(error.getMessage()).toLowerCase();
        Throwable cause = error;
        while (cause.getCause() != null) {
            cause = cause.getCause();
            msg += " " + String.valueOf(cause.getMessage()).toLowerCase();
        }
        if (msg.contains("401") || msg.contains("403") || msg.contains("unauthorized")
                || msg.contains("invalid api key") || msg.contains("authentication")) {
            return ErrorClass.FATAL;
        }
        if (msg.contains("400") || msg.contains("invalid request") || msg.contains("content_filter")
                || msg.contains("context length")) {
            return ErrorClass.FATAL;
        }
        // 429 / 5xx / timeout / connection → TRANSIENT
        return ErrorClass.TRANSIENT;
    }

    /** 是否 429 类（冷却决策用） */
    public boolean isRateLimit(Throwable error) {
        String msg = String.valueOf(error.getMessage()).toLowerCase();
        Throwable cause = error;
        while (cause.getCause() != null) {
            cause = cause.getCause();
            msg += " " + String.valueOf(cause.getMessage()).toLowerCase();
        }
        return msg.contains("429") || msg.contains("rate limit") || msg.contains("too many requests")
                || msg.contains("overloaded") || msg.contains("quota");
    }

    /** 从异常文本提取 Retry-After 提示的毫秒数（无则 -1） */
    public long extractRetryAfterMs(Throwable error) {
        String msg = String.valueOf(error.getMessage());
        var m = java.util.regex.Pattern.compile("(?i)retry[- ]after[^0-9]{0,10}(\\d+)").matcher(msg);
        if (m.find()) {
            long v = Long.parseLong(m.group(1));
            return v > 3600 ? v * 1000 : v; // 秒或毫秒启发
        }
        return -1;
    }

    /** 模型是否在冷却期内 */
    public boolean isCoolingDown(String modelId) {
        Long until = cooldownUntil.get(modelId);
        return until != null && System.currentTimeMillis() < until;
    }

    /** 冷却剩余毫秒（未冷却 = 0） */
    public long cooldownRemainingMs(String modelId) {
        Long until = cooldownUntil.get(modelId);
        return until == null ? 0 : Math.max(0, until - System.currentTimeMillis());
    }

    /**
     * 将模型压入冷却。retryAfterMs &lt; 0 用缺省 30s；超过 fail-fast 上限不冷却（返回 false，调用方 fail-fast）。
     */
    public boolean cooldown(String modelId, long retryAfterMs) {
        long ms = retryAfterMs > 0 ? retryAfterMs : DEFAULT_COOLDOWN_MS;
        if (ms > FAIL_FAST_MS) {
            log.warn("[Failover] {} 重试等待 {}ms 超上限，fail-fast", modelId, ms);
            return false;
        }
        cooldownUntil.put(modelId, System.currentTimeMillis() + ms);
        log.info("[Failover] {} 冷却 {}ms", modelId, ms);
        return true;
    }

    /** 模型成功响应后清除冷却 */
    public void markHealthy(String modelId) {
        cooldownUntil.remove(modelId);
    }

    /**
     * 沿链选出下一个可用模型：跳过冷却中的，最多 MAX_ATTEMPTS 个。
     *
     * @param failedModel 刚失败的模型
     * @param chain       fallback 链（有序，不含 primary）
     * @return 下一个候选，链耗尽返回 null
     */
    public String nextCandidate(String failedModel, List<String> chain) {
        if (chain == null || chain.isEmpty()) {
            return null;
        }
        int tried = 0;
        for (String candidate : chain) {
            if (candidate.equals(failedModel) || tried++ >= MAX_ATTEMPTS) {
                continue;
            }
            if (!isCoolingDown(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    // ---- auto fallback 状态机 ----

    /** 记录 fallback 发生（original→fallback）；已是 fallback 态则保持 original 不变 */
    public void recordFallback(String sessionId, String originalModel, String fallbackModel) {
        FallbackState existing = fallbackState.get(sessionId);
        String origin = existing != null ? existing.originalModel() : originalModel;
        fallbackState.put(sessionId, new FallbackState(origin, fallbackModel, false));
    }

    /** 当前会话是否处于 fallback 态（需要公告/reprobe） */
    public FallbackState currentFallback(String sessionId) {
        return fallbackState.get(sessionId);
    }

    /** 公告已发出（幂等：每状态变化一次） */
    public void markAnnounced(String sessionId) {
        FallbackState s = fallbackState.get(sessionId);
        if (s != null) {
            fallbackState.put(sessionId, new FallbackState(s.originalModel(), s.fallbackModel(), true));
        }
    }

    /** 原模型恢复：清除状态（调用方切回并公告） */
    public String clearFallback(String sessionId) {
        FallbackState s = fallbackState.remove(sessionId);
        return s != null ? s.originalModel() : null;
    }

    /** fallback 链最大尝试次数 */
    public int maxAttempts() {
        return MAX_ATTEMPTS;
    }
}
