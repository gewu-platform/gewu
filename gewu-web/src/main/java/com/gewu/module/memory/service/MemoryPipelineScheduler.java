package com.gewu.module.memory.service;

import com.gewu.module.memory.mapper.MemoryCandidateMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 记忆管线调度器（V2.23.0 MA4，自管单线程 ScheduledExecutorService，
 * 对齐 ScheduleService 线程模型与隔离红线：单用户异常只告警，绝不中断主循环）。
 *
 * <p>触发：每 30 分钟扫一轮有 pending 候选的用户，逐用户跑 consolidation。
 * 失败静默降级（本轮质量下降，下轮重试），候选终态兜底由 MemoryConsolidationService 保证。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryPipelineScheduler implements org.springframework.beans.factory.DisposableBean {

    /** 扫描间隔（秒） */
    static final long INTERVAL_SECONDS = 1800;

    private final MemoryCandidateMapper candidateMapper;
    private final MemoryConsolidationService consolidationService;
    private final java.util.concurrent.ScheduledExecutorService executor =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "memory-consolidation");
                t.setDaemon(true);
                return t;
            });
    /** 最近扫描到的有候选用户（避免每轮重复扫全表；简化实现：tick 内直接查 distinct users） */
    private final Map<Long, Long> lastRunAt = new ConcurrentHashMap<>();

    @jakarta.annotation.PostConstruct
    public void start() {
        executor.scheduleWithFixedDelay(this::tick, INTERVAL_SECONDS, INTERVAL_SECONDS,
                java.util.concurrent.TimeUnit.SECONDS);
        log.info("[MA4] 记忆 consolidation 调度器已启动（间隔 {}s）", INTERVAL_SECONDS);
    }

    void tick() {
        try {
            // 找有 pending 候选的用户（distinct；实现走 mapper 通用查询按需扩展——当前规模直接全量扫描 pending）
            List<Long> userIds = candidateMapper.selectPendingUserIds(MAX_USERS_PER_TICK);
            for (Long userId : userIds) {
                try {
                    Map<String, Integer> stat = consolidationService.consolidateUser(userId);
                    if (stat.get("promoted") > 0 || stat.get("rejected") > 0) {
                        log.info("[MA4] consolidation 完成：userId={}, {}", userId, stat);
                    }
                } catch (Exception e) {
                    // 隔离红线：单用户失败只告警
                    log.warn("[MA4] 单用户 consolidation 失败（不影响其余）：userId={}, err={}", userId, e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("[MA4] consolidation tick 异常（下轮重试）：err={}", e.getMessage());
        }
    }

    static final int MAX_USERS_PER_TICK = 50;

    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
