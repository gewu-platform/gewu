package com.gewu.module.agent.dispatch;

import com.gewu.module.audit.service.AuditService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * V2.11.0 R1 T1.2：异步派发执行器（fire-and-forget）；V2.12.1 T1 幂等受理 + T3 执行超时看门狗。
 *
 * <p>职责：受理异步子 Agent 任务——受理即写 task_runtime（queued）、立即向调用方返回 runId、
 * 任务提交独立线程池执行；执行前后维护运行时状态机（running/completed/failed），
 * 生命周期四态事件（subagent_started/running/completed/failed）由
 * {@code SubAgentRunner.runSubAgent} 实现方继续发布，与本执行器同 runId 串联。</p>
 *
 * <p>取舍记录（V2.11.0-PLAN R1）：进程内固定线程池 + 表留档，不引消息队列；
 * 池队列无界（受理不会因背压被拒，排队的任务在 task_runtime 中保持 queued 可查）。
 * 应用重启时未完成任务由 TaskRuntimeRecovery 统一标记 failed（T1.4 简版恢复）。</p>
 *
 * <p>线程模型：子任务在线程池线程上执行，DispatchScope/ThreadLocal 语义不跨线程传递——
 * runSubAgent 内部会以传入的 {@link DispatchContext} 重建子会话上下文，
 * 深度防护（编排树仅一层）在受理时已由工具层同步校验。</p>
 *
 * <p><b>V2.12.1 T1 幂等受理</b>：带幂等键的 submit 重载——同键重复受理（调度器重试/多实例双跳）
 * 不新建任务、不重复执行，直接返回既有行 runId；幂等键为 null 时行为与 V2.11.0 完全一致。</p>
 *
 * <p><b>V2.12.1 T3 执行超时预算</b>（{@code gewu.task.exec-timeout-ms}，默认 600000=10 分钟，
 * 0=关闭）：受理后注册看门狗，超时将仍在 running 的行标记 failed('exec timeout') 并记审计
 * （audit action={@code agent.exec_timeout}）；对执行线程做<b>尽力中断（interrupt）但不强杀</b>——
 * 子 Agent/工作流若不响应中断仍可能继续运行，但其终态写入会被状态机拒绝（行已 failed，
 * 终态不可迁移），结果不再生效。排队等待（queued）不计入执行时长，看门狗仅对已进入
 * running 的行生效。</p>
 */
@Slf4j
@Component
public class AsyncTaskDispatcher implements DisposableBean {

    /** 异步派发线程池大小（对齐同步批量派发的并发收敛上限） */
    static final int POOL_SIZE = 4;

    /** V2.12.1 T3：执行超时统一失败文案（看门狗标记 failed 用） */
    public static final String EXEC_TIMEOUT_MSG = "exec timeout";

    /** V2.12.1 T3：执行超时审计动作 */
    static final String AUDIT_ACTION_EXEC_TIMEOUT = "agent.exec_timeout";

    private final SubAgentRunner subAgentRunner;
    private final TaskRuntimeService taskRuntimeService;
    private final Executor executor;

    /** V2.12.1 T3：执行超时预算（毫秒；<=0 关闭看门狗）。配置 gewu.task.exec-timeout-ms，默认 600000 */
    private final long execTimeoutMs;

    /** V2.12.1 T3：超时审计（旁路留档；测试场景可为 null） */
    private final AuditService auditService;

    /** runId → 执行线程（看门狗中断目标；任务开始执行时登记，结束时移除） */
    private final ConcurrentHashMap<String, Thread> runningThreads = new ConcurrentHashMap<>();

    /** V3.0.0 R5/T5.3：异步受理预检（余额不足 429 拒收，与同步入口一致）；测试场景可为 null */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.gewu.module.billing.service.TenantBillingService billingService;

    /** V2.12.1 T3：看门狗调度线程池（execTimeoutMs<=0 时不创建） */
    private final ScheduledExecutorService watchdogPool;

    @Autowired
    public AsyncTaskDispatcher(SubAgentRunner subAgentRunner, TaskRuntimeService taskRuntimeService,
                               AuditService auditService,
                               @Value("${gewu.task.exec-timeout-ms:600000}") long execTimeoutMs,
                               @Value("${gewu.task.pool-size:4}") int poolSize) {
        this(subAgentRunner, taskRuntimeService, boundedExecutor(poolSize), auditService, execTimeoutMs);
    }

    /** 兼容入口：默认执行器 + 看门狗关闭（测试/脚本场景） */
    public AsyncTaskDispatcher(SubAgentRunner subAgentRunner, TaskRuntimeService taskRuntimeService) {
        this(subAgentRunner, taskRuntimeService, defaultExecutor(), null, 0);
    }

    /** 测试与定制入口：执行器可注入（同步直跑/捕获不执行等）；看门狗关闭 */
    public AsyncTaskDispatcher(SubAgentRunner subAgentRunner, TaskRuntimeService taskRuntimeService,
                               Executor executor) {
        this(subAgentRunner, taskRuntimeService, executor, null, 0);
    }

    /** 全参入口（测试可开看门狗与审计） */
    AsyncTaskDispatcher(SubAgentRunner subAgentRunner, TaskRuntimeService taskRuntimeService,
                        Executor executor, AuditService auditService, long execTimeoutMs) {
        this.subAgentRunner = subAgentRunner;
        this.taskRuntimeService = taskRuntimeService;
        this.executor = executor;
        this.auditService = auditService;
        this.execTimeoutMs = execTimeoutMs;
        this.watchdogPool = execTimeoutMs > 0
                ? Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "async-dispatch-watchdog");
                    t.setDaemon(true);
                    return t;
                })
                : null;
    }

    private static ExecutorService defaultExecutor() {
        return boundedExecutor(POOL_SIZE);
    }

    /** V3.0.0 R6/T6.2：池大小可配（gewu.task.pool-size，默认 4）——多实例按实例数线性叠加，部署时按核数与模型并发预算收紧 */
    private static ExecutorService boundedExecutor(int poolSize) {
        int size = poolSize > 0 ? poolSize : POOL_SIZE;
        AtomicInteger seq = new AtomicInteger();
        return Executors.newFixedThreadPool(size, r -> {
            Thread t = new Thread(r, "async-dispatch-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * 异步受理一个子 Agent 任务：立即返回 runId，任务入池后台执行。
     *
     * <p>授权校验（allowedWorkers/深度防护）由工具层在受理前同步完成——
     * 非法派发不会进入本方法，受理即视为有效任务。</p>
     *
     * @return 受理句柄 runId（与 task_runtime 行、生命周期事件三者同值）
     */
    public String submit(String workerAgentId, String task, DispatchContext ctx) {
        return submit(TaskRuntimeService.TYPE_SUBAGENT, workerAgentId, task, ctx);
    }

    /**
     * V2.12.0 R5/T5.1：指定 task_type 的异步受理重载——调度 agent_message 触发链路复用
     * 本执行器（task_runtime 留档同款、runId 串联），但留档 task_type 标记为 agent_message。
     * 既有语义零改变：受理即留档 queued、立即返回 runId、任务入池后台执行。
     *
     * @param taskType 留档 task_type（如 TaskRuntimeService.TYPE_SUBAGENT / 调度侧 agent_message）
     * @return 受理句柄 runId（与 task_runtime 行、生命周期事件三者同值）
     */
    public String submit(String taskType, String workerAgentId, String task, DispatchContext ctx) {
        // V3.0.0 R5/T5.3：异步受理预检与同步链路一致——租户余额不足时 429 拒收（模型/调度可见）；
        // 上下文未设（后台/测试）跳过。受理点拒绝即不留档（无 runId 泄漏）。
        assertTenantBillingPrecheck();
        String runId = UUID.randomUUID().toString();
        // 受理即留档（queued）；落库失败不阻断执行（旁路留档语义）——无幂等键，与 V2.11.0 行为完全一致
        taskRuntimeService.recordQueued(runId, taskType,
                workerAgentId, ctx == null ? null : ctx.getParentSessionId(), task);
        return dispatch(runId, taskType, workerAgentId, task, ctx);
    }

    /**
     * V2.12.1 T1：带幂等键的异步受理重载——调度触发去重入口。
     *
     * <p>幂等语义：同键已有受理行（调度器重试/多实例双跳重复投递）时<b>不新建任务、不重复执行</b>，
     * 直接返回既有行 runId；幂等键为 null/blank 时等价 4 参版本（零改变）；留档失败
     * （DB 异常，旁路语义）时无幂等保护照常执行并返回新生成的 runId。</p>
     *
     * @param idempotencyKey 幂等键（调度触发为 schedule:{id}:{tick毫秒}，重试加 :attempt-N 后缀）
     * @return 实际生效的 runId（幂等命中时为既有行 runId）
     */
    public String submit(String taskType, String workerAgentId, String task, DispatchContext ctx,
                         String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return submit(taskType, workerAgentId, task, ctx);
        }
        String runId = UUID.randomUUID().toString();
        String effectiveRunId = taskRuntimeService.recordQueued(runId, taskType, workerAgentId,
                ctx == null ? null : ctx.getParentSessionId(), task, idempotencyKey);
        if (effectiveRunId == null) {
            // 留档失败旁路：照常执行（无幂等保护，与既有受理失败语义一致）
            return dispatch(runId, taskType, workerAgentId, task, ctx);
        }
        if (!effectiveRunId.equals(runId)) {
            // 幂等命中：同一幂等键已受理过——不新建任务、不重复执行
            log.info("[async-dispatch] 幂等命中，跳过重复受理：idemKey={}, existingRunId={}, ignoredRunId={}",
                    idempotencyKey, effectiveRunId, runId);
            return effectiveRunId;
        }
        return dispatch(effectiveRunId, taskType, workerAgentId, task, ctx);
    }

    /** 批量异步受理：每个子任务独立 runId，返回 runId 列表（顺序与入参一致） */
    public List<String> submitBatch(List<String> workerAgentIds, List<String> tasks, DispatchContext ctx) {
        List<String> runIds = new java.util.ArrayList<>(workerAgentIds.size());
        for (int i = 0; i < workerAgentIds.size(); i++) {
            runIds.add(submit(workerAgentIds.get(i), tasks.get(i), ctx));
        }
        return runIds;
    }

    /** 提交执行 + 注册看门狗（受理公共尾段） */
    private String dispatch(String runId, String taskType, String workerAgentId, String task, DispatchContext ctx) {
        ScheduledFuture<?> watchdog = scheduleWatchdog(runId, workerAgentId);
        // V3.0.0 R5/T5.2：受理线程显式快照租户上下文（禁 InheritableThreadLocal——线程池复用会串号）
        final Long _tenantSnapshot = com.gewu.infrastructure.tenant.TenantContext.get();
        try {
            executor.execute(() -> {
                runningThreads.put(runId, Thread.currentThread());
                if (_tenantSnapshot != null && _tenantSnapshot > 0) {
                    com.gewu.infrastructure.tenant.TenantContext.set(_tenantSnapshot);
                }
                try {
                    execute(runId, workerAgentId, task, ctx);
                } finally {
                    if (_tenantSnapshot != null && _tenantSnapshot > 0) {
                        com.gewu.infrastructure.tenant.TenantContext.clear();
                    }
                    runningThreads.remove(runId);
                    if (watchdog != null) {
                        watchdog.cancel(false);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            // 理论不可达（无界队列）；兜底：任务标记 failed，避免 queued 永久悬挂
            if (watchdog != null) {
                watchdog.cancel(false);
            }
            log.error("[async-dispatch] 任务提交被拒（兜底标记失败）：runId={}, worker={}", runId, workerAgentId);
            taskRuntimeService.markFailed(runId, "task submit rejected: " + e.getMessage(), null);
            throw e;
        }
        log.info("[async-dispatch] 已受理异步任务：runId={}, taskType={}, worker={}, parentSession={}",
                runId, taskType, workerAgentId, ctx == null ? null : ctx.getParentSessionId());
        return runId;
    }

    private void execute(String runId, String workerAgentId, String task, DispatchContext ctx) {
        long startedAtMs = System.currentTimeMillis();
        try {
            taskRuntimeService.markRunning(runId);
            SubAgentResult result = subAgentRunner.runSubAgent(workerAgentId, task, ctx, runId);
            taskRuntimeService.markCompleted(runId,
                    result == null ? null : result.finalAnswer(),
                    System.currentTimeMillis() - startedAtMs);
            log.info("[async-dispatch] 异步任务完成：runId={}, worker={}", runId, workerAgentId);
        } catch (Exception e) {
            log.warn("[async-dispatch] 异步任务失败：runId={}, worker={}, {}",
                    runId, workerAgentId, e.getMessage());
            taskRuntimeService.markFailed(runId,
                    e.getMessage() == null ? "未知异常" : e.getMessage(),
                    System.currentTimeMillis() - startedAtMs);
        }
    }

    /**
     * V2.12.1 T3：注册执行超时看门狗（受理后调用；execTimeoutMs&lt;=0 返回 null=关闭）。
     *
     * <p>语义留档：</p>
     * <ul>
     *   <li>到点检查时行仍在 running 才干预（终态不可迁移——正常完成/失败的任务不会被误标）；
     *       仍在排队（queued，如线程池积压）不算执行时长，不干预。</li>
     *   <li>超时处理：markFailed('exec timeout') → 记审计 agent.exec_timeout（旁路）→
     *       对执行线程尽力 interrupt。<b>不强杀线程</b>：子 Agent/工作流若不响应中断仍可能
     *       继续占用线程直至自然结束，但其结果写入会被状态机拒绝（行已 failed），语义上已终止。</li>
     *   <li>线程占用完全可控需强制回收，属多实例/池治理范畴（V3.0.0 R6），本版本不做。</li>
     * </ul>
     */
    private ScheduledFuture<?> scheduleWatchdog(String runId, String workerAgentId) {
        if (execTimeoutMs <= 0 || watchdogPool == null) {
            return null;
        }
        return watchdogPool.schedule(() -> {
            try {
                boolean marked = taskRuntimeService.markFailed(runId, EXEC_TIMEOUT_MSG, execTimeoutMs);
                if (!marked) {
                    // 已终态（正常收尾赢得竞争）或仍在排队：不干预
                    return;
                }
                log.warn("[async-dispatch] 执行超时看门狗触发：runId={}, worker={}, timeoutMs={}",
                        runId, workerAgentId, execTimeoutMs);
                if (auditService != null) {
                    auditService.record(AUDIT_ACTION_EXEC_TIMEOUT, "task_runtime", runId,
                            Map.of("workerAgentId", workerAgentId == null ? "" : workerAgentId,
                                    "timeoutMs", execTimeoutMs), false);
                }
                Thread worker = runningThreads.get(runId);
                if (worker != null) {
                    worker.interrupt(); // 尽力中断，不强杀（语义见方法注释）
                }
            } catch (Exception e) {
                log.warn("[async-dispatch] 看门狗执行异常（不影响任务本体）：runId={}, err={}",
                        runId, e.getMessage());
            }
        }, execTimeoutMs, TimeUnit.MILLISECONDS);
    }

    /** 优雅停机：中断在途任务（重启后由 TaskRuntimeRecovery 标记 failed，闭环）+ 停看门狗 */
    @Override
    public void destroy() {
        if (executor instanceof ExecutorService pool) {
            pool.shutdownNow();
        }
        if (watchdogPool != null) {
            watchdogPool.shutdownNow();
        }
    }
    /** V3.0.0 R5/T5.3：受理预检（与同步入口 billingService.precheck 语义一致；未装配/无上下文跳过） */
    private void assertTenantBillingPrecheck() {
        if (billingService == null || !com.gewu.infrastructure.tenant.TenantContext.isSet()) {
            return;
        }
        billingService.precheck(com.gewu.infrastructure.tenant.TenantContext.getOrDefault());
    }

}
