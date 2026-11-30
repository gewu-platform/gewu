package com.gewu.module.agent.tools;

import com.gewu.module.agent.dispatch.TaskRuntimeService;
import com.gewu.module.agent.entity.TaskRuntimeEntity;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R1 T1.3：task_status / task_result 认领查询工具测试（纯逻辑，mock 运行时服务）。
 */
class TaskQueryToolTest {

    private final TaskRuntimeService runtime = mock(TaskRuntimeService.class);
    private final TaskQueryTool tool = new TaskQueryTool(runtime);

    private TaskRuntimeEntity row(String status, String resultDigest, String errorMsg, Long durationMs) {
        TaskRuntimeEntity e = new TaskRuntimeEntity();
        e.setRunId("run-1");
        e.setTaskType("subagent");
        e.setStatus(status);
        e.setWorkerAgentId("worker-a");
        e.setPayloadDigest("任务摘要");
        e.setResultDigest(resultDigest);
        e.setErrorMsg(errorMsg);
        e.setDurationMs(durationMs);
        return e;
    }

    @Test
    void taskStatus_各状态文案与提示() {
        when(runtime.getByRunId("run-1"))
                .thenReturn(row(TaskRuntimeService.STATUS_RUNNING, null, null, null))
                .thenReturn(row(TaskRuntimeService.STATUS_COMPLETED, "结果", null, 100L));

        String running = tool.taskStatus("run-1");
        String completed = tool.taskStatus("run-1");

        assertThat(running).contains("running（执行中）").contains("task_result 认领");
        assertThat(completed).contains("completed（已完成）").contains("100ms");
        verifyTwoLookups();
    }

    @Test
    void taskStatus_参数缺失与未知runId() {
        assertThat(tool.taskStatus(null)).contains("缺少 runId");
        assertThat(tool.taskStatus(" ")).contains("缺少 runId");
        when(runtime.getByRunId("ghost")).thenReturn(null);
        assertThat(tool.taskStatus("ghost")).contains("未找到任务").contains("ghost");
    }

    @Test
    void taskResult_已完成返回结果摘要() {
        when(runtime.getByRunId("run-1")).thenReturn(
                row(TaskRuntimeService.STATUS_COMPLETED, "结论：已完成盘点", null, 100L));

        assertThat(tool.taskResult("run-1"))
                .contains("已完成").contains("结论：已完成盘点");
    }

    @Test
    void taskResult_未完成提示等待_失败返回原因() {
        when(runtime.getByRunId("run-1"))
                .thenReturn(row(TaskRuntimeService.STATUS_QUEUED, null, null, null))
                .thenReturn(row(TaskRuntimeService.STATUS_FAILED, null, "子 Agent 未启用", 5L))
                .thenReturn(row(TaskRuntimeService.STATUS_COMPLETED, "", null, 1L));

        String queued = tool.taskResult("run-1");
        String failed = tool.taskResult("run-1");
        String emptyResult = tool.taskResult("run-1");

        assertThat(queued).contains("尚未完成").contains("task_status");
        assertThat(failed).contains("执行失败").contains("子 Agent 未启用").contains("重新派发");
        // 空结果摘要兜底文案
        assertThat(emptyResult).contains("未产出文本结果");
    }

    @Test
    void taskResult_参数缺失与未知runId() {
        assertThat(tool.taskResult(null)).contains("缺少 runId");
        when(runtime.getByRunId("ghost")).thenReturn(null);
        assertThat(tool.taskResult("ghost")).contains("未找到任务");
    }

    private void verifyTwoLookups() {
        org.mockito.Mockito.verify(runtime, org.mockito.Mockito.times(2)).getByRunId("run-1");
    }
}
