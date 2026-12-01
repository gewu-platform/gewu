package com.gewu.module.agent.dispatch;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * V2.11.0 R1 T1.2：异步派发执行器（fire-and-forget）。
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
 */
@Slf4j
@Component
public class AsyncTaskDispatcher implements DisposableBean {

    /** 异步派发线程池大小（对齐同步批量派发的并发收敛上限） */
    static final int POOL_SIZE = 4;

    private final SubAgentRunner subAgentRunner;
    private final TaskRuntimeService taskRuntimeService;
    private final Executor executor;

    @Autowired
    public AsyncTaskDispatcher(SubAgentRunner subAgentRunner, TaskRuntimeService taskRuntimeService) {
        this(subAgentRunner, taskRuntimeService, defaultExecutor());
    }

    /** 测试与定制入口：执行器可注入（同步直跑/捕获不执行等） */
    public AsyncTaskDispatcher(SubAgentRunner subAgentRunner, TaskRuntimeService taskRuntimeService,
                               Executor executor) {
        this.subAgentRunner = subAgentRunner;
        this.taskRuntimeService = taskRuntimeService;
        this.executor = executor;
    }

    private static ExecutorService defaultExecutor() {
        AtomicInteger seq = new AtomicInteger();
        return Executors.newFixedThreadPool(POOL_SIZE, r -> {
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
        String runId = UUID.randomUUID().toString();
        // 受理即留档（queued）；落库失败不阻断执行（旁路留档语义）
        taskRuntimeService.recordQueued(runId, taskType,
                workerAgentId, ctx == null ? null : ctx.getParentSessionId(), task);
        try {
            executor.execute(() -> execute(runId, workerAgentId, task, ctx));
        } catch (RejectedExecutionException e) {
            // 理论不可达（无界队列）；兜底：任务标记 failed，避免 queued 永久悬挂
            log.error("[async-dispatch] 任务提交被拒（兜底标记失败）：runId={}, worker={}", runId, workerAgentId);
            taskRuntimeService.markFailed(runId, "task submit rejected: " + e.getMessage(), null);
            throw e;
        }
        log.info("[async-dispatch] 已受理异步任务：runId={}, taskType={}, worker={}, parentSession={}",
                runId, taskType, workerAgentId, ctx == null ? null : ctx.getParentSessionId());
        return runId;
    }

    /** 批量异步受理：每个子任务独立 runId，返回 runId 列表（顺序与入参一致） */
    public List<String> submitBatch(List<String> workerAgentIds, List<String> tasks, DispatchContext ctx) {
        List<String> runIds = new java.util.ArrayList<>(workerAgentIds.size());
        for (int i = 0; i < workerAgentIds.size(); i++) {
            runIds.add(submit(workerAgentIds.get(i), tasks.get(i), ctx));
        }
        return runIds;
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

    /** 优雅停机：中断在途任务（重启后由 TaskRuntimeRecovery 标记 failed，闭环） */
    @Override
    public void destroy() {
        if (executor instanceof ExecutorService pool) {
            pool.shutdownNow();
        }
    }
}
