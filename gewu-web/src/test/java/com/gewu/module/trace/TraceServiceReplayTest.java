package com.gewu.module.trace;

import com.gewu.module.chat.entity.TokenUsage;
import com.gewu.module.chat.mapper.TokenUsageMapper;
import com.gewu.module.monitor.entity.LlmCallLog;
import com.gewu.module.monitor.mapper.LlmCallLogMapper;
import com.gewu.module.workflow.entity.WorkflowRuntimeEntity;
import com.gewu.module.workflow.mapper.WorkflowRuntimeMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.12.0 R2/T2.2：整体回放聚合（按 runId 聚合 token_usage + llm_call_log + workflow_runtime + 说明字段）
 * 与 T2.3 导出挂点调用。
 */
class TraceServiceReplayTest {

    private TokenUsageMapper tokenUsageMapper;
    private LlmCallLogMapper llmCallLogMapper;
    private WorkflowRuntimeMapper workflowRuntimeMapper;
    private TraceExporter exporter;
    private TraceService service;

    @BeforeEach
    void setUp() {
        tokenUsageMapper = mock(TokenUsageMapper.class);
        llmCallLogMapper = mock(LlmCallLogMapper.class);
        workflowRuntimeMapper = mock(WorkflowRuntimeMapper.class);
        exporter = mock(TraceExporter.class);
        service = new TraceService(tokenUsageMapper, llmCallLogMapper, workflowRuntimeMapper, exporter);
        when(workflowRuntimeMapper.selectList(any())).thenReturn(List.of());
    }

    @Test
    void 回放聚合两表数据与汇总说明() {
        LlmCallLog call = new LlmCallLog();
        call.setRunId("run-1");
        call.setModelName("deepseek-chat");
        call.setPromptTokens(100);
        call.setCompletionTokens(50);
        call.setStatus("success");
        TokenUsage usage = new TokenUsage();
        usage.setRunId("run-1");
        usage.setTotalTokens(150);
        usage.setCost(new BigDecimal("0.001000"));
        when(llmCallLogMapper.selectList(any())).thenReturn(List.of(call));
        when(tokenUsageMapper.selectList(any())).thenReturn(List.of(usage));

        TraceView view = service.replay("run-1");

        assertThat(view.getRunId()).isEqualTo("run-1");
        assertThat(view.getLlmCalls()).hasSize(1);
        assertThat(view.getTokenUsages()).hasSize(1);
        assertThat(view.getSummary().get("llmCallCount")).isEqualTo(1);
        assertThat(view.getSummary().get("totalPromptTokens")).isEqualTo(100);
        assertThat(view.getSummary().get("totalCompletionTokens")).isEqualTo(50);
        assertThat(view.getSummary().get("totalTokens")).isEqualTo(150);
        assertThat(view.getSummary().get("totalCost")).isEqualTo(new BigDecimal("0.001000"));
        assertThat(view.getWorkflowRuns()).isEmpty();
        assertThat(view.getSummary().get("workflowRunCount")).isEqualTo(0);
        // 生命周期事件语义说明字段必返（无事件表，复核修正）
        assertThat(view.getLifecycleNote()).isNotBlank();
        // T2.3：聚合完成后经 TraceExporter 导出（空实现 Bean 挂点）
        ArgumentCaptor<TraceView> captor = ArgumentCaptor.forClass(TraceView.class);
        verify(exporter).export(captor.capture());
        assertThat(captor.getValue().getRunId()).isEqualTo("run-1");
    }

    @Test
    void 无数据时返回空链路与零汇总() {
        when(llmCallLogMapper.selectList(any())).thenReturn(List.of());
        when(tokenUsageMapper.selectList(any())).thenReturn(List.of());

        TraceView view = service.replay("run-missing");

        assertThat(view.getLlmCalls()).isEmpty();
        assertThat(view.getTokenUsages()).isEmpty();
        assertThat(view.getWorkflowRuns()).isEmpty();
        assertThat(view.getSummary().get("llmCallCount")).isEqualTo(0);
        assertThat(view.getSummary().get("totalTokens")).isEqualTo(0);
        assertThat(view.getSummary().get("workflowRunCount")).isEqualTo(0);
        assertThat(view.getSummary().get("workflowTotalDurationMs")).isEqualTo(0L);
        assertThat(view.getSummary().get("errorCount")).isEqualTo(0L); // stream().count() 为 long
        assertThat(view.getLifecycleNote()).isNotBlank();
    }

    @Test
    void 回放聚合包含workflow_runtime运行留档() {
        WorkflowRuntimeEntity run = new WorkflowRuntimeEntity();
        run.setId(1L);
        run.setRunId("run-wf");
        run.setWorkflowId("wf-demo");
        run.setStatus("success");
        run.setDurationMs(321L);
        when(workflowRuntimeMapper.selectList(any())).thenReturn(List.of(run));
        when(llmCallLogMapper.selectList(any())).thenReturn(List.of());
        when(tokenUsageMapper.selectList(any())).thenReturn(List.of());

        TraceView view = service.replay("run-wf");

        assertThat(view.getWorkflowRuns())
                .extracting(WorkflowRuntimeEntity::getRunId)
                .containsExactly("run-wf");
        assertThat(view.getSummary().get("workflowRunCount")).isEqualTo(1);
        assertThat(view.getSummary().get("workflowTotalDurationMs")).isEqualTo(321L);
        assertThat(view.getLifecycleNote()).contains("workflow_runtime");
        verify(exporter).export(any(TraceView.class));
    }
}
