package com.gewu.common;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * V2.17.5/F-重试：统一重试策略（指数退避 + full jitter）。
 *
 * <p>审计 feat-03 #4：此前重试逻辑散落各处（MinIO 懒重试、Redis 兜底等各自实现），
 * 统一收敛后：指数退避 base×2^n 上限 cap，等待时间全抖动（full jitter = [0, delay)）——
 * 避免多实例/多请求同步重试风暴；仅重试瞬态异常（retryOn 判定），副作用操作由调用方
 * 保证幂等（与 F-幂等键扩展同源原则）。</p>
 *
 * <p>用法：{@code RetryPolicy.execute(() -> minio.put(...), 3, 200, ex -> ex instanceof StorageException);}</p>
 */
public final class RetryPolicy {

    private RetryPolicy() {
    }

    /**
     * 带重试执行。
     *
     * @param attempts    总尝试次数（≥1；1 = 不重试）
     * @param baseDelayMs 首次重试基础延迟（指数退避基数）
     * @param maxDelayMs  单次等待上限
     * @param retryOn     可重试异常判定（瞬态错误；返回 false 立即抛出）
     * @return 首次成功的结果
     */
    public static <T> T execute(Supplier<T> action, int attempts, long baseDelayMs,
                                long maxDelayMs, java.util.function.Predicate<Exception> retryOn) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                return action.get();
            } catch (RuntimeException e) {
                last = e;
                if (attempt >= attempts || !retryOn.test(e)) {
                    throw e;
                }
                long delay = Math.min(baseDelayMs * (1L << (attempt - 1)), maxDelayMs);
                // full jitter：[0, delay) 随机，防同步重试风暴
                long sleep = delay > 0 ? ThreadLocalRandom.current().nextLong(delay) : 0;
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("重试等待被中断", ie);
                }
            }
        }
        throw last; // 不可达（attempts ≥ 1 时循环内必然 return 或 throw）
    }

    /** 无返回值便捷重载 */
    public static void executeRunnable(Runnable action, int attempts, long baseDelayMs,
                                       long maxDelayMs, java.util.function.Predicate<Exception> retryOn) {
        execute(() -> {
            action.run();
            return null;
        }, attempts, baseDelayMs, maxDelayMs, retryOn);
    }
}
