package com.gewu.module.schedule.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.gewu.module.schedule.entity.ScheduleEntity;
import com.gewu.module.schedule.mapper.ScheduleMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 最小调度器（V2.11.0 R2 T2.1）。
 *
 * <p>线程模型：自管单线程 {@link ScheduledExecutorService}（对齐 AsyncTaskDispatcher 的
 * 不引新依赖取舍；Spring @Scheduled 按固定频率轮询亦可，但自管 tick 便于测试注入与优雅停机）。
 * tick 间隔固定 10s：扫描 enabled=1 且 next_run_at &lt;= now 的调度行逐个触发。</p>
 *
 * <p>隔离红线（T2.1）：cron 解析失败 / 单任务触发异常 / 留档异常均只告警，
 * 绝不阻断主循环——每个任务的触发在 try/catch 中完全隔离，单任务抛错不影响
 * 本轮其余任务与下一轮扫描。</p>
 *
 * <p>时间基线：触发时的执行窗下界取（last_run_at 之前定义的）next_run_at 而非当前时钟，
 * 计算下一次触发点一律以 max(now, 本轮应触发时间) 为起点，慢轮询不产生快进连锁触发。
 * 重启恢复（T2.1）：启动时重算所有 enabled 行的 next_run_at——基于 cron 的按当前时间向后
 * 取下一匹配点，基于 interval 的按 now + interval；错过的时间窗不补跑（避免重启突发风暴）。</p>
 *
 * <p>时区：cron/间隔统一按服务器默认时区（部署约定 Asia/Shanghai，与日志/审计时间一致）。</p>
 */
@Slf4j
@Service
public class ScheduleService implements DisposableBean {

    /** 主循环 tick 间隔（秒）：扫描周期即最小触发精度 */
    static final long TICK_SECONDS = 10;

    /** 间隔型最小间隔下限：防止误配 0/负数导致每轮空转 */
    static final long MIN_INTERVAL_SECONDS = 1;

    private final ScheduleMapper scheduleMapper;
    private final ScheduleExecutionService executionService;
    private final ScheduledExecutorService scheduler;
    /** 可注入时钟（测试用）；生产为系统默认时区 */
    private final ZoneId zone;

    /**
     * V2.12.1 T4：调度触发失败额外重试次数（指数退避）。0=关闭（默认，与既有单次触发行为一致）；
     * 建议生产置 1。配置 GEWU_SCHEDULE_RETRY_MAX。
     */
    @Value("${gewu.schedule.retry-max:0}")
    int scheduleRetryMax;

    /** V2.12.1 T4：重试退避基线毫秒（指数：backoff * 2^(attempt-1)）。配置 GEWU_SCHEDULE_RETRY_BACKOFF_MS */
    @Value("${gewu.schedule.retry-backoff-ms:30000}")
    long scheduleRetryBackoffMs;

    /** 退避睡眠（V2.12.1 T4；包内可替换用于测试）。约定：不抛出，被中断则恢复中断位后返回 */
    java.util.function.LongConsumer backoffSleeper = ms -> {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[Schedule] 退避睡眠被中断，放弃后续重试");
        }
    };

    @Autowired
    public ScheduleService(ScheduleMapper scheduleMapper, ScheduleExecutionService executionService) {
        this(scheduleMapper, executionService,
                Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "schedule-dispatcher");
                    t.setDaemon(true);
                    return t;
                }), ZoneId.systemDefault());
    }

    /** 测试入口：调度器与 时区可注入 */
    ScheduleService(ScheduleMapper scheduleMapper, ScheduleExecutionService executionService,
                    ScheduledExecutorService scheduler, ZoneId zone) {
        this.scheduleMapper = scheduleMapper;
        this.executionService = executionService;
        this.scheduler = scheduler;
        this.zone = zone;
    }

    // ==================== 启动恢复（T2.1：服务重启重算 next_run_at） ====================

    /**
     * 应用就绪后重算所有 enabled 调度的 next_run_at（错过的时间窗不补跑）。
     * 失败只告警不阻断启动。
     *
     * @return 重算行数
     */
    @EventListener(ApplicationReadyEvent.class)
    public int recalculateNextRunOnStartup() {
        return recalculateNextRunOnStartup(LocalDateTime.now(zone));
    }

    /** visible for testing：可注入时间 */
    int recalculateNextRunOnStartup(LocalDateTime now) {
        List<ScheduleEntity> rows;
        try {
            rows = scheduleMapper.selectList(new LambdaQueryWrapper<ScheduleEntity>()
                    .eq(ScheduleEntity::getEnabled, 1));
        } catch (Exception e) {
            log.warn("[Schedule] 启动恢复扫描失败（不阻断启动）：err={}", e.getMessage());
            return 0;
        }
        int recalculated = 0;
        for (ScheduleEntity row : rows) {
            try {
                LocalDateTime next = computeNextRun(row, now);
                ScheduleEntity patch = new ScheduleEntity();
                patch.setId(row.getId());
                patch.setNextRunAt(next);
                scheduleMapper.updateById(patch);
                recalculated++;
                log.info("[Schedule] 启动恢复重算 next_run_at：id={}, name={}, next={}",
                        row.getId(), row.getName(), next);
            } catch (Exception e) {
                // 单行重算失败（如 cron 表达式损坏）不阻断其余行与启动
                log.warn("[Schedule] 启动恢复重算失败（跳过该行）：id={}, name={}, err={}",
                        row.getId(), row.getName(), e.getMessage());
            }
        }
        return recalculated;
    }

    // ==================== 主循环 ====================

    /** 启动主循环（对齐 TaskRuntimeRecovery 的就绪时机；测试可不调用而手动驱动 tick） */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        scheduler.scheduleWithFixedDelay(this::tickSafely, TICK_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
        log.info("[Schedule] 调度器主循环已启动（tick={}s）", TICK_SECONDS);
    }

    /** 主循环单轮：任何异常都不允许逃出本方法（守护线程抛错会静默终止后续 tick） */
    void tickSafely() {
        try {
            tick(LocalDateTime.now(zone));
        } catch (Exception e) {
            log.warn("[Schedule] 主循环 tick 异常（不阻断后续轮询）：err={}", e.getMessage());
        }
    }

    /**
     * 单轮扫描：触发所有到期的 enabled 调度。visible for testing（可注入时间）。
     *
     * @return 本轮触发的调度数
     */
    int tick(LocalDateTime now) {
        List<ScheduleEntity> due;
        try {
            due = scheduleMapper.selectList(new LambdaQueryWrapper<ScheduleEntity>()
                    .eq(ScheduleEntity::getEnabled, 1)
                    .le(ScheduleEntity::getNextRunAt, now));
        } catch (Exception e) {
            log.warn("[Schedule] 到期扫描失败（跳过本轮）：err={}", e.getMessage());
            return 0;
        }
        if (due.isEmpty()) {
            return 0;
        }
        log.info("[Schedule] 本轮到期调度 {} 个", due.size());
        int triggered = 0;
        for (ScheduleEntity row : due) {
            // 逐任务完全隔离：单任务任何异常只告警，不影响其余任务与主循环
            try {
                if (triggerOne(row, now)) {
                    triggered++;
                }
            } catch (Exception e) {
                log.warn("[Schedule] 调度触发异常（已隔离，继续其余任务）：id={}, name={}, err={}",
                        row.getId(), row.getName(), e.getMessage());
            }
        }
        return triggered;
    }

    /**
     * 触发单个到期调度：执行（内部含留档，V2.12.1 T2 带确定性幂等键）→
     * 失败时按指数退避重试（T4）→ 回写 last_run_at → 重算 next_run_at。
     * next_run_at 重算失败时降级为禁用位不动的原地告警（下次 tick 会重试触发——
     * V2.12.1 起重复投递由确定性幂等键去重，不会重复执行）。
     */
    /** @return true = 本实例抢占成功并完成触发；false = 抢占失败（其他实例已触发） */
    private boolean triggerOne(ScheduleEntity row, LocalDateTime now) {
        LocalDateTime previousNext = row.getNextRunAt();
        log.info("[Schedule] 触发调度：id={}, name={}, payloadType={}, payloadRef={}",
                row.getId(), row.getName(), row.getPayloadType(), row.getPayloadRef());
        // 回写重算提前到抢占前（以本轮应触发时间为基准，避免慢轮询快进）
        LocalDateTime base = previousNext != null && previousNext.isAfter(now) ? previousNext : now;
        LocalDateTime next;
        try {
            next = computeNextRun(row, base);
        } catch (Exception e) {
            // cron 解析失败等：不阻断主循环；next_run_at CAS 写回原值（下轮重试），语义与旧版一致
            log.warn("[Schedule] next_run_at 重算失败（CAS 保持原值下轮重试）：id={}, name={}, err={}",
                    row.getId(), row.getName(), e.getMessage());
            next = previousNext;
        }

        // V3.0.0 R6/T6.1：多实例抢占——CAS 式回写 next_run_at（乐观锁：eq 旧值 set 新值），
        // 仅抢到（affected=1）的实例执行触发；输者直接跳过，多实例双跳不再依赖幂等键兜底。
        // 幂等键保留作二道防线（实例在 CAS 后、执行前崩溃时的下轮重扫去重）。
        int claimed;
        try {
            claimed = scheduleMapper.update(null, new LambdaUpdateWrapper<ScheduleEntity>()
                    .eq(ScheduleEntity::getId, row.getId())
                    .eq(ScheduleEntity::getNextRunAt, previousNext)
                    .set(ScheduleEntity::getNextRunAt, next));
        } catch (Exception e) {
            // 抢占查询异常：回退旧语义（照常触发，幂等键兼底），不因 CAS 本身阻断调度
            log.warn("[Schedule] CAS 抢占异常（回退旧语义）：id={}, err={}", row.getId(), e.getMessage());
            claimed = 1;
        }
        if (claimed != 1) {
            log.info("[Schedule] 抢占失败（其他实例已触发）：id={}, name={}", row.getId(), row.getName());
            return false;
        }

        // V2.12.1 T2：确定性幂等键 = schedule:{id}:{scheduledTick 毫秒}（本轮 next_run_at 时间戳）。
        // 同一触发点被重复投递（调度器重试/next_run_at 回写失败后的下轮重扫）时，
        // 幂等键命中既有受理行，不重复执行
        String idempotencyKey = idempotencyKey(row.getId(), previousNext);
        executeWithRetry(row, idempotencyKey);

        // next_run_at 已由 CAS 写定；此处仅回写 last_run_at
        try {
            ScheduleEntity patch = new ScheduleEntity();
            patch.setId(row.getId());
            patch.setLastRunAt(now);
            scheduleMapper.updateById(patch);
        } catch (Exception e) {
            log.warn("[Schedule] last_run_at 回写失败（不影响已触发的执行留档）：id={}, err={}",
                    row.getId(), e.getMessage());
        }
        return true;
    }

    // ==================== V2.12.1 T2/T4：幂等键与触发重试 ====================

    /** V2.12.1 T2：调度触发幂等键（next_run_at 毫秒时间戳；缺失时回退 unknown，不撞索引） */
    static String idempotencyKey(Long scheduleId, LocalDateTime scheduledTick, ZoneId zone) {
        if (scheduledTick == null) {
            return "schedule:" + scheduleId + ":unknown";
        }
        long tickMs = scheduledTick.atZone(zone).toInstant().toEpochMilli();
        return "schedule:" + scheduleId + ":" + tickMs;
    }

    private String idempotencyKey(Long scheduleId, LocalDateTime scheduledTick) {
        return idempotencyKey(scheduleId, scheduledTick, zone);
    }

    /**
     * V2.12.1 T4：触发执行 + 失败指数退避重试。
     *
     * <p>失败判定（isTriggerFailed）：留档终态 failed（受理前失败或同步工作流执行失败）→ 重试；
     * 未受理（runId=null）/行缺失（留档旁路失败）→ 不重试；agent_message 异步受理成功
     * （queued）即视为触发成功——受理后的异步执行失败不做调度级重试（fire-and-forget 不变）。</p>
     *
     * <p>重试语义：额外重试 scheduleRetryMax 次（0=关闭，默认，与既有单次触发零差异）；
     * 第 N 次重试幂等键 = 基础键 + {@code :attempt-N}（避免与首轮受理行撞幂等唯一索引）；
     * 退避 = backoffMs × 2^(attempt-1)。退避睡眠在调度器单线程上执行——与既有「同步执行
     * 工作流阻塞 tick」同一取舍，重试次数有上限故阻塞有界。重试次数经本方法日志留档。</p>
     */
    void executeWithRetry(ScheduleEntity row, String baseIdempotencyKey) {
        int maxAttempts = Math.max(0, scheduleRetryMax) + 1;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            String idemKey = attempt == 0
                    ? baseIdempotencyKey
                    : baseIdempotencyKey + ":attempt-" + attempt;
            String runId;
            try {
                runId = executionService.execute(row, idemKey);
            } catch (Exception e) {
                // execute 内部已失败隔离不外抛；此处兑底按未受理处理（不阻断主循环）
                log.warn("[Schedule] 触发执行异常（按未受理处理）：id={}, attempt={}, err={}",
                        row.getId(), attempt, e.getMessage());
                runId = null;
            }
            if (runId == null) {
                // 未受理（未留档）：重试无法改善，直接返回（对齐 isTriggerFailed 的保守不重试）
                log.warn("[Schedule] 触发未受理（未留档），不重试：id={}, attempt={}/{}, idemKey={}",
                        row.getId(), attempt + 1, maxAttempts, idemKey);
                return;
            }
            if (!executionService.isTriggerFailed(runId)) {
                if (attempt > 0) {
                    log.info("[Schedule] 重试成功：id={}, attempt={}, runId={}", row.getId(), attempt, runId);
                }
                return;
            }
            log.warn("[Schedule] 触发失败（留档 failed）：id={}, attempt={}/{}, runId={}, idemKey={}",
                    row.getId(), attempt + 1, maxAttempts, runId, idemKey);
            if (attempt < maxAttempts - 1) {
                long backoff = scheduleRetryBackoffMs * (1L << attempt);
                log.info("[Schedule] {}ms 后重试（指数退避）：id={}, nextAttempt={}/{}, idemKey={}",
                        backoff, row.getId(), attempt + 2, maxAttempts, idemKey + ":attempt-" + (attempt + 1));
                backoffSleeper.accept(backoff);
                if (Thread.currentThread().isInterrupted()) {
                    log.warn("[Schedule] 线程被中断，放弃后续重试：id={}", row.getId());
                    return;
                }
            }
        }
    }

    // ==================== next_run_at 计算（校验共用） ====================

    /**
     * 计算下一次触发时间：cron 型按 CronExpression 向后取下一匹配点；
     * interval 型为 base + intervalSeconds。二者皆无 / 皆有为非法配置，抛 IllegalArgumentException。
     */
    LocalDateTime computeNextRun(ScheduleEntity row, LocalDateTime base) {
        return computeNextRun(row.getCron(), row.getIntervalSeconds(), base);
    }

    /** visible for testing：纯函数便于 cron 解析单测 */
    public static LocalDateTime computeNextRun(String cron, Long intervalSeconds, LocalDateTime base) {
        boolean hasCron = cron != null && !cron.isBlank();
        boolean hasInterval = intervalSeconds != null;
        if (hasCron == hasInterval) {
            throw new IllegalArgumentException("cron 与 intervalSeconds 必须二选一");
        }
        if (hasCron) {
            CronExpression expr;
            try {
                expr = CronExpression.parse(cron.trim());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("cron 表达式非法: " + cron + "（" + e.getMessage() + "）");
            }
            LocalDateTime next = expr.next(base);
            if (next == null) {
                throw new IllegalArgumentException("cron 表达式无后续匹配时间: " + cron);
            }
            return next;
        }
        if (intervalSeconds < MIN_INTERVAL_SECONDS) {
            throw new IllegalArgumentException("intervalSeconds 必须 >= " + MIN_INTERVAL_SECONDS);
        }
        return plusSeconds(base, intervalSeconds);
    }

    /** plusSeconds 的 Temporal 泛型收口（LocalDateTime 上等价 plusSeconds，隔离包装以便测试断言） */
    private static LocalDateTime plusSeconds(LocalDateTime base, long seconds) {
        return base.plus(Duration.ofSeconds(seconds));
    }

    /**
     * 新增/更新前的合法性校验（controller 与 service 共用）：时间配置二选一 + cron 可解析。
     * 校验失败抛 IllegalArgumentException（controller 转 400）。
     */
    public static void validate(String cron, Long intervalSeconds) {
        computeNextRun(cron, intervalSeconds, LocalDateTime.now());
    }

    @Override
    public void destroy() {
        scheduler.shutdownNow();
    }
}
