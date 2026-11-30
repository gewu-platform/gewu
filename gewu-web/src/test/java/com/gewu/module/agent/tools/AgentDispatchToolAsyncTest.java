package com.gewu.module.agent.tools;

import com.gewu.module.agent.dispatch.AsyncTaskDispatcher;
import com.gewu.module.agent.dispatch.DispatchContext;
import com.gewu.module.agent.dispatch.DispatchScope;
import com.gewu.module.agent.dispatch.SubAgentResult;
import com.gewu.module.agent.dispatch.SubAgentRunner;
import com.gewu.module.agent.dispatch.TaskRuntimeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R1 T1.2：agent_dispatch / agent_dispatch_batch 的 async 参数测试。
 *
 * <p>红线验证：async 缺省/false 为同步语义零改变（同线程等待结果回流，不走异步受理）；
 * async=true 立即返回 runId、不阻塞、执行移交线程池；未授权会话同步/异步同样拒绝。</p>
 */
class AgentDispatchToolAsyncTest {

    private SubAgentRunner runner;
    private TaskRuntimeService runtime;
    /** 捕获型执行器：任务入队不执行（模拟线程池后台语义） */
    private AtomicReference<Runnable> capturedTask;
    private AgentDispatchTool tool;
    private AgentDispatchBatchTool batchTool;
    private DispatchContext ctx;

    @BeforeEach
    void setUp() {
        runner = mock(SubAgentRunner.class);
        runtime = mock(TaskRuntimeService.class);
        capturedTask = new AtomicReference<>();
        AsyncTaskDispatcher dispatcher = new AsyncTaskDispatcher(runner, runtime,
                (Executor) capturedTask::set);
        tool = new AgentDispatchTool(runner, dispatcher);
        batchTool = new AgentDispatchBatchTool(runner, dispatcher);
        ctx = DispatchContext.builder()
                .parentUserId(1L).parentSessionId("session-m")
                .callerAgentId("master-a").allowedWorkers(List.of("worker-a", "worker-b"))
                .build();
        DispatchScope.set(ctx);
    }

    @AfterEach
    void tearDown() {
        DispatchScope.clear();
    }

    @Test
    void async派发_立即返回runId_不阻塞等待子执行() {
        String out = tool.dispatch("worker-a", "长任务", true);

        assertThat(out).contains("runId=").contains("task_status").contains("task_result");
        // 受理已登记 queued，但任务在池中未执行
        verify(runtime).recordQueued(anyString(), eq("subagent"), eq("worker-a"), eq("session-m"), eq("长任务"));
        verify(runner, never()).runSubAgent(anyString(), anyString(), any());
        verify(runner, never()).runSubAgent(anyString(), anyString(), any(), anyString());
        // 手动触发池任务 → 后台执行路径接管（runId 串联）
        Runnable task = capturedTask.get();
        assertThat(task).isNotNull();
        SubAgentResult ok = new SubAgentResult("后台结果", 1, List.of());
        when(runner.runSubAgent(anyString(), anyString(), any(), anyString())).thenReturn(ok);
        task.run();
        verify(runner).runSubAgent(eq("worker-a"), eq("长任务"), any(DispatchContext.class), anyString());
        verify(runtime).markCompleted(anyString(), eq("后台结果"), any());
    }

    @Test
    void 默认同步语义_不受理异步_结果同线程回流() {
        when(runner.runSubAgent(eq("worker-a"), eq("任务"), eq(ctx)))
                .thenReturn(new SubAgentResult("同步结果", 3, List.of("search")));

        String outFalse = tool.dispatch("worker-a", "任务", false);
        String outOmitted = tool.dispatch("worker-a", "任务", false);

        assertThat(outFalse).contains("执行完成").contains("同步结果");
        assertThat(outOmitted).contains("同步结果");
        // 同步路径不得触碰异步受理
        verify(runtime, never()).recordQueued(anyString(), anyString(), anyString(), anyString(), anyString());
        // 同线程等待（红线：语义零改变）——runner 在调用线程上被调用
        verify(runner, times(2)).runSubAgent(eq("worker-a"), eq("任务"), eq(ctx));
    }

    @Test
    void 未授权会话_异步派发同样拒绝且不入队() {
        DispatchScope.clear();

        String out = tool.dispatch("worker-a", "任务", true);

        assertThat(out).contains("拒绝");
        verify(runtime, never()).recordQueued(anyString(), anyString(), anyString(), anyString(), anyString());
        verify(runner, never()).runSubAgent(anyString(), anyString(), any());
    }

    @Test
    void worker越权_异步与同步一致拒绝() {
        String out = tool.dispatch("worker-未授权", "任务", true);

        assertThat(out).contains("拒绝").contains("allowedWorkers");
        verify(runtime, never()).recordQueued(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void 批量异步派发_每个子任务独立受理返回runId清单() {
        String out = batchTool.dispatchBatch("worker-a,worker-b", "任务一|任务二", true);

        assertThat(out).contains("已异步受理 2 个子任务")
                .contains("【worker-a】runId=").contains("【worker-b】runId=");
        verify(runtime).recordQueued(anyString(), eq("subagent"), eq("worker-a"), eq("session-m"), eq("任务一"));
        verify(runtime).recordQueued(anyString(), eq("subagent"), eq("worker-b"), eq("session-m"), eq("任务二"));
        verify(runner, never()).runSubAgent(anyString(), anyString(), any());
        assertThat(capturedTask.get()).isNotNull();
    }
}
