package com.gewu.module.agent.dispatch;

import com.gewu.module.audit.service.AuditService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R1 T1.2：异步派发执行器测试（纯逻辑：mock SubAgentRunner/TaskRuntimeService，执行器可注入）。
 *
 * <p>覆盖：受理即返回 runId 并登记 queued、后台执行成功标记 completed（含结果摘要）、
 * 后台执行异常标记 failed（null 消息兜底「未知异常」）、批量受理逐个独立 runId、
 * 提交被拒兜底标记 failed、受理留档先于执行。</p>
 */
class AsyncTaskDispatcherTest {

    /** 直跑执行器：submit 内同步执行（替代线程池，测试确定性） */
    private static final Executor DIRECT = Runnable::run;

    private SubAgentRunner runner;
    private TaskRuntimeService runtime;

    private AsyncTaskDispatcher newDispatcher(Executor executor) {
        runner = mock(SubAgentRunner.class);
        runtime = mock(TaskRuntimeService.class);
        return new AsyncTaskDispatcher(runner, runtime, executor);
    }

    @Test
    void 受理即返回runId并登记queued_后台执行完成标记completed() {
        AsyncTaskDispatcher dispatcher = newDispatcher(DIRECT);
        SubAgentResult ok = new SubAgentResult("结论：完成", 2, List.of("calculator"));
        when(runner.runSubAgent(anyString(), anyString(), any(), anyString())).thenReturn(ok);

        String runId = dispatcher.submit("worker-a", "算个账", DispatchContext.builder()
                .parentSessionId("session-1").parentUserId(7L).build());

        assertThat(runId).isNotBlank();
        // 受理登记：queued、subagent 类型、载荷摘要、父会话
        verify(runtime).recordQueued(eq(runId), eq("subagent"), eq("worker-a"), eq("session-1"), eq("算个账"));
        // 执行走 4 参重载（runId 串联生命周期事件与运行时表）
        verify(runner).runSubAgent(eq("worker-a"), eq("算个账"), any(DispatchContext.class), eq(runId));
        verify(runtime).markRunning(runId);
        verify(runtime).markCompleted(eq(runId), eq("结论：完成"), any());
        verify(runtime, never()).markFailed(anyString(), anyString(), any());
    }

    @Test
    void 后台执行异常_标记failed并携带原因() throws Exception {
        // 真实线程池执行，模拟 fire-and-forget 路径（异常不得向受理方传播）
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch done = new CountDownLatch(1);
        try {
            AsyncTaskDispatcher dispatcher = newDispatcher(pool);
            when(runner.runSubAgent(anyString(), anyString(), any(), anyString()))
                    .thenThrow(new IllegalStateException("子 Agent 未启用: worker-x"));
            org.mockito.Mockito.doAnswer(inv -> {
                done.countDown();
                return true;
            }).when(runtime).markFailed(anyString(), anyString(), any());

            String runId = dispatcher.submit("worker-x", "任务", null);

            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            verify(runtime).markRunning(runId);
            ArgumentCaptor<String> msg = ArgumentCaptor.forClass(String.class);
            verify(runtime).markFailed(eq(runId), msg.capture(), any());
            assertThat(msg.getValue()).contains("子 Agent 未启用");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 后台执行异常_消息为null时兜底未知异常文案() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch done = new CountDownLatch(1);
        try {
            AsyncTaskDispatcher dispatcher = newDispatcher(pool);
            // RuntimeException 无消息 → failed 文案应兜底为「未知异常」
            when(runner.runSubAgent(anyString(), anyString(), any(), anyString()))
                    .thenAnswer(inv -> {
                        throw new RuntimeException();
                    });
            org.mockito.Mockito.doAnswer(inv -> {
                done.countDown();
                return true;
            }).when(runtime).markFailed(anyString(), anyString(), any());

            dispatcher.submit("w", "t", null);

            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            verify(runtime).markFailed(anyString(), eq("未知异常"), any());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 批量受理_每个子任务独立runId_留档先于执行() {
        // 捕获型执行器：任务入队不执行，验证受理语义与 queued 可查
        List<Runnable> captured = new java.util.ArrayList<>();
        AsyncTaskDispatcher dispatcher = newDispatcher(captured::add);

        List<String> runIds = dispatcher.submitBatch(
                List.of("w1", "w2"), List.of("t1", "t2"), null);

        assertThat(runIds).hasSize(2);
        assertThat(runIds.get(0)).isNotEqualTo(runIds.get(1));
        assertThat(captured).hasSize(2);
        verify(runtime).recordQueued(eq(runIds.get(0)), eq("subagent"), eq("w1"), isNull(), eq("t1"));
        verify(runtime).recordQueued(eq(runIds.get(1)), eq("subagent"), eq("w2"), isNull(), eq("t2"));
        // 任务尚未执行：不得出现 running/终态
        verify(runtime, never()).markRunning(anyString());
        verify(runtime, never()).markCompleted(anyString(), anyString(), any());
    }

    @Test
    void 提交被拒_兜底标记failed并向调用方抛出() {
        AsyncTaskDispatcher dispatcher = newDispatcher(r -> {
            throw new RejectedExecutionException("pool down");
        });

        assertThatThrownBy(() -> dispatcher.submit("w", "t", null))
                .isInstanceOf(RejectedExecutionException.class);
        verify(runtime).markFailed(anyString(), contains("task submit rejected"), any());
    }

    // ==================== V2.12.1 T1：幂等受理 / T3：执行超时看门狗 ====================

    @Test
    void 幂等命中_返回既有runId且不重复执行() {
        List<Runnable> captured = new java.util.ArrayList<>();
        AsyncTaskDispatcher dispatcher = newDispatcher(captured::add);
        // 受理撞幂等键：返回既有行 runId（与新生成的 UUID 不同）
        when(runtime.recordQueued(anyString(), anyString(), anyString(), any(), anyString(), eq("schedule:1:100")))
                .thenReturn("run-existing");

        String runId = dispatcher.submit("subagent", "worker-a", "任务", null, "schedule:1:100");

        assertThat(runId).isEqualTo("run-existing");
        // 幂等命中：任务不入执行池、不进状态机
        assertThat(captured).isEmpty();
        verify(runtime, never()).markRunning(anyString());
        verify(runtime, never()).markCompleted(anyString(), anyString(), any());
    }

    @Test
    void 幂等键为null_等价既有4参入口照常执行() {
        AsyncTaskDispatcher dispatcher = newDispatcher(Runnable::run);
        when(runtime.recordQueued(anyString(), anyString(), anyString(), any(), anyString(), any()))
                .thenReturn("run-ignored");

        // null 键：走既有 5 参 recordQueued（不触及幂等重载），照常受理执行
        String runId = dispatcher.submit("subagent", "worker-a", "任务", null, null);

        verify(runtime).recordQueued(eq(runId), eq("subagent"), eq("worker-a"), any(), eq("任务"));
        verify(runtime, never()).recordQueued(anyString(), anyString(), anyString(), any(), anyString(), any());
        verify(runtime).markRunning(runId);
        verify(runtime).markCompleted(eq(runId), any(), any());
    }

    @Test
    void 超时看门狗_超时标记execTimeout并记审计且尽力中断线程() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch timedOut = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        try {
            runner = mock(SubAgentRunner.class);
            runtime = mock(TaskRuntimeService.class);
            AuditService audit = mock(AuditService.class);
            AsyncTaskDispatcher dispatcher =
                    new AsyncTaskDispatcher(runner, runtime, pool, audit, 200);
            when(runtime.recordQueued(anyString(), anyString(), anyString(), any(), anyString()))
                    .thenReturn(true);
            // runSubAgent 可被中断（sleep 收到 interrupt 后抛出，证明看门狗已尽力 interrupt）
            when(runner.runSubAgent(anyString(), anyString(), any(), anyString()))
                    .thenAnswer(inv -> {
                        try {
                            Thread.sleep(5000);
                        } catch (InterruptedException ie) {
                            interrupted.countDown();
                            throw ie;
                        }
                        return new SubAgentResult("不应到达", 0, List.of());
                    });
            when(runtime.markFailed(anyString(), eq(AsyncTaskDispatcher.EXEC_TIMEOUT_MSG), any()))
                    .thenAnswer(inv -> {
                        timedOut.countDown();
                        return true;
                    });

            dispatcher.submit("subagent", "worker-slow", "长任务", null);

            // 看门狗 200ms 到点：markFailed('exec timeout') + 审计（timeout 容忍看门狗线程调度延迟）
            verify(runtime, timeout(3000)).markFailed(anyString(), eq(AsyncTaskDispatcher.EXEC_TIMEOUT_MSG), any());
            verify(audit, timeout(3000)).record(eq(AsyncTaskDispatcher.AUDIT_ACTION_EXEC_TIMEOUT),
                    eq("task_runtime"), anyString(), any(), eq(false));
            // 尽力中断：执行线程收到 interrupt（不强杀，线程自行退出）
            assertThat(interrupted.await(3, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 超时关闭_无看门狗_长任务正常完成零超时干预() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch done = new CountDownLatch(1);
        try {
            runner = mock(SubAgentRunner.class);
            runtime = mock(TaskRuntimeService.class);
            // execTimeoutMs=0：看门狗关闭（关闭语义，对齐 GEWU_TASK_EXEC_TIMEOUT_MS=0）
            AsyncTaskDispatcher dispatcher =
                    new AsyncTaskDispatcher(runner, runtime, pool, mock(AuditService.class), 0);
            when(runtime.recordQueued(anyString(), anyString(), anyString(), any(), anyString()))
                    .thenReturn(true);
            when(runner.runSubAgent(anyString(), anyString(), any(), anyString()))
                    .thenAnswer(inv -> {
                        done.countDown();
                        return new SubAgentResult("慢但完成", 1, List.of());
                    });

            String runId = dispatcher.submit("subagent", "worker-slow", "长任务", null);

            assertThat(done.await(3, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(100); // 给潜在误触发的看门狗留窗口
            verify(runtime, never()).markFailed(anyString(), eq(AsyncTaskDispatcher.EXEC_TIMEOUT_MSG), any());
            verify(runtime).markCompleted(eq(runId), any(), any());
        } finally {
            pool.shutdownNow();
        }
    }
}
