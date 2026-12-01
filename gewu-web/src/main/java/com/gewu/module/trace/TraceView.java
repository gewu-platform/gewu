package com.gewu.module.trace;

import com.gewu.module.chat.entity.TokenUsage;
import com.gewu.module.monitor.entity.LlmCallLog;
import com.gewu.module.workflow.entity.WorkflowRuntimeEntity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * V2.12.0 R2/T2.2：整体回放视图——按轮次 runId 聚合的单次执行链路。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TraceView {

    /** 轮次 runId（查询键） */
    private String runId;

    /** 生成时间 */
    private LocalDateTime generatedAt;

    /** 该 runId 下全部 LLM 调用日志（llm_call_log，按创建时间升序） */
    private List<LlmCallLog> llmCalls;

    /** 该 runId 下全部 token 消耗记录（token_usage，按创建时间升序） */
    private List<TokenUsage> tokenUsages;

    /** 该 runId 下工作流运行留档（workflow_runtime，按 id 升序；无记录为空列表） */
    private List<WorkflowRuntimeEntity> workflowRuns;

    /** 汇总：调用数、token 合计、费用合计、工作流运行数/总耗时等 */
    private Map<String, Object> summary;

    /**
     * 生命周期事件语义说明（V2.12.0 复核修正）：
     * 本项目无生命周期事件持久化表——子代理生命周期事件（subagent_started/running/completed/failed）
     * 经 SSE 实时推送不留档；父子关系可经「llm_call_log/token_usage.session_id →
     * chat_session.parent_session_id」的会话父子链还原，本接口返回三类可用数据
     * （token_usage / llm_call_log / workflow_runtime）+ 本说明字段。
     */
    private String lifecycleNote;
}
