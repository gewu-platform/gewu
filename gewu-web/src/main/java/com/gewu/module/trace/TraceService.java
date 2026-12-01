package com.gewu.module.trace;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.module.chat.entity.TokenUsage;
import com.gewu.module.chat.mapper.TokenUsageMapper;
import com.gewu.module.monitor.entity.LlmCallLog;
import com.gewu.module.monitor.mapper.LlmCallLogMapper;
import com.gewu.module.workflow.entity.WorkflowRuntimeEntity;
import com.gewu.module.workflow.mapper.WorkflowRuntimeMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V2.12.0 R2/T2.2：整体回放——按轮次 runId 聚合「检索 → 工具 → 生成」链路。
 *
 * <p>数据面：token_usage + llm_call_log 两表按 run_id 等值查询（V10 迁移新增列 + 索引），
 * 另按 runId 聚合 workflow_runtime 运行留档（V11 迁移新增列 + 索引）；
 * 生命周期事件无持久化表（SSE 实时推送不留档），返回说明字段
 * 并给出经会话父子链还原父子关系的语义说明（复核修正）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TraceService {

    static final String LIFECYCLE_NOTE =
            "本项目无生命周期事件持久化表：子代理生命周期事件（subagent_started/running/completed/failed）"
                    + "经 SSE 实时推送不留档，故本回放仅含 token_usage、llm_call_log 与 workflow_runtime 三类数据。"
                    + "父子轮次关系可经 chat_session.parent_session_id 会话父子链还原"
                    + "（子代理 span 的 sessionId 即子会话 ID）。";

    private final TokenUsageMapper tokenUsageMapper;
    private final LlmCallLogMapper llmCallLogMapper;
    private final WorkflowRuntimeMapper workflowRuntimeMapper;
    private final TraceExporter traceExporter;

    /**
     * 按 runId 聚合回放链路；聚合完成后经 TraceExporter 导出（当前 Noop）。
     */
    public TraceView replay(String runId) {
        List<LlmCallLog> calls = llmCallLogMapper.selectList(
                new LambdaQueryWrapper<LlmCallLog>()
                        .eq(LlmCallLog::getRunId, runId)
                        .orderByAsc(LlmCallLog::getCreateTime));
        List<TokenUsage> usages = tokenUsageMapper.selectList(
                new LambdaQueryWrapper<TokenUsage>()
                        .eq(TokenUsage::getRunId, runId)
                        .orderByAsc(TokenUsage::getCreateTime));
        List<WorkflowRuntimeEntity> workflowRuns = workflowRuntimeMapper.selectList(
                new LambdaQueryWrapper<WorkflowRuntimeEntity>()
                        .eq(WorkflowRuntimeEntity::getRunId, runId)
                        .orderByAsc(WorkflowRuntimeEntity::getId));

        TraceView view = TraceView.builder()
                .runId(runId)
                .generatedAt(LocalDateTime.now())
                .llmCalls(calls)
                .tokenUsages(usages)
                .workflowRuns(workflowRuns)
                .summary(summarize(calls, usages, workflowRuns))
                .lifecycleNote(LIFECYCLE_NOTE)
                .build();

        traceExporter.export(view);
        return view;
    }

    private Map<String, Object> summarize(List<LlmCallLog> calls, List<TokenUsage> usages,
                                          List<WorkflowRuntimeEntity> workflowRuns) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("llmCallCount", calls.size());
        summary.put("tokenUsageCount", usages.size());
        summary.put("workflowRunCount", workflowRuns.size());
        summary.put("totalPromptTokens", calls.stream()
                .mapToInt(c -> c.getPromptTokens() != null ? c.getPromptTokens() : 0).sum());
        summary.put("totalCompletionTokens", calls.stream()
                .mapToInt(c -> c.getCompletionTokens() != null ? c.getCompletionTokens() : 0).sum());
        summary.put("totalTokens", usages.stream()
                .mapToInt(u -> u.getTotalTokens() != null ? u.getTotalTokens() : 0).sum());
        summary.put("totalCost", usages.stream()
                .map(u -> u.getCost() != null ? u.getCost() : java.math.BigDecimal.ZERO)
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add));
        summary.put("workflowTotalDurationMs", workflowRuns.stream()
                .mapToLong(w -> w.getDurationMs() != null ? w.getDurationMs() : 0L).sum());
        summary.put("errorCount", calls.stream()
                .filter(c -> c.getStatus() != null && !"success".equals(c.getStatus())).count());
        return summary;
    }
}
