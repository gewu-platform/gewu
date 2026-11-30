package com.gewu.module.agent.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * Agent 事件流 DTO
 *
 * 事件类型：iteration/thought/action/tool_result/approval_required/done/error
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentStreamResponse {

    /** 事件类型 */
    private String eventType;

    /** 文本内容（thought/done/error） */
    private String content;

    /** 迭代轮次（1 起） */
    private Integer iteration;

    /** 工具名（action/tool_result/approval_required） */
    private String toolName;

    /** 工具参数 JSON（action/approval_required） */
    private String toolInput;

    /** 审批调用 ID（approval_required） */
    private String toolCallId;

    /** 模型 ID（done） */
    private String modelId;

    /** 已用工具列表（done） */
    private List<String> toolsUsed;

    /** RAG 检索命中数（rag：>0 命中 / 0 无命中 / -1 检索失败，P8b） */
    private Integer ragHits;

    /** V2.9.1 T1: RAG 证据详情（rag 事件）：chunkId/docName/quote/score/rerankScore，供前端溯源栏与卷尾引证索引 */
    private List<Map<String, Object>> evidence;

    /** V2.9.1 T2: run 轨迹摘要（rag 事件）：id/retrieveMs/steps[]{key,detail,durationMs}，供前端 run 卡 trace（不造假步骤，rerank 关闭时不列） */
    private Map<String, Object> run;

    /** 累计输入 token（done，P8a 多轮合计） */
    private Integer inputTokens;

    /** 累计输出 token（done，P8a 多轮合计） */
    private Integer outputTokens;

    // ==================== V2.10.0 R1：子 Agent 生命周期事件 ====================

    /** 子 Agent 生命周期事件：本次派发运行标识（每次派发独立生成） */
    private String runId;

    /** 子 Agent 生命周期事件：worker Agent 标识 */
    private String workerAgentId;

    /** 子 Agent 生命周期事件：子会话 ID（与父会话 parentSessionId 树形关联） */
    private String childSessionId;

    /** 子 Agent 生命周期事件：受理时间（epoch ms） */
    private Long startedAt;

    /** 子 Agent 生命周期事件：执行时长（completed/failed 终态携带，epoch ms 起算） */
    private Long durationMs;

    public static AgentStreamResponse iteration(int iteration) {
        return AgentStreamResponse.builder().eventType("iteration").iteration(iteration).build();
    }

    public static AgentStreamResponse thought(String thought, int iteration) {
        return AgentStreamResponse.builder().eventType("thought").content(thought).iteration(iteration).build();
    }

    public static AgentStreamResponse action(String toolName, String toolInput, int iteration) {
        return AgentStreamResponse.builder().eventType("action")
                .toolName(toolName).toolInput(toolInput).iteration(iteration).build();
    }

    public static AgentStreamResponse toolResult(String toolName, String observation, int iteration) {
        return AgentStreamResponse.builder().eventType("tool_result")
                .toolName(toolName).content(observation).iteration(iteration).build();
    }

    /** 增量文本（逐 token 流式推送，前端累计拼接） */
    public static AgentStreamResponse delta(String content, int iteration) {
        return AgentStreamResponse.builder().eventType("delta")
                .content(content).iteration(iteration).build();
    }

    public static AgentStreamResponse approvalRequired(String toolCallId, String toolName, String toolInput) {
        return AgentStreamResponse.builder().eventType("approval_required")
                .toolCallId(toolCallId).toolName(toolName).toolInput(toolInput).build();
    }

    public static AgentStreamResponse done(String finalAnswer, int iterationCount,
                                           List<String> toolsUsed, String modelId) {
        return AgentStreamResponse.builder().eventType("done")
                .content(finalAnswer).iteration(iterationCount)
                .toolsUsed(toolsUsed).modelId(modelId).build();
    }

    /** RAG 注入结果事件（P8b） */
    /** RAG 注入结果事件（P8b）：仅命中计数 */
    public static AgentStreamResponse rag(int hits) {
        return AgentStreamResponse.builder().eventType("rag").ragHits(hits).build();
    }

    /** RAG 注入结果事件（V2.9.1 T1/T2）：命中计数 + 证据详情 + run 轨迹摘要 */
    public static AgentStreamResponse rag(int hits, List<Map<String, Object>> evidence, Map<String, Object> run) {
        return AgentStreamResponse.builder().eventType("rag").ragHits(hits)
                .evidence(evidence).run(run).build();
    }

    /** RAG 无命中/失败事件（V2.11.0 R5/T5.3）：带绑定 trace 摘要 */
    public static AgentStreamResponse rag(int hits, Map<String, Object> run) {
        return AgentStreamResponse.builder().eventType("rag").ragHits(hits).run(run).build();
    }

    /** done 带 token 统计（P8a 会话模式多轮合计） */
    public static AgentStreamResponse done(String finalAnswer, int iterationCount,
                                           List<String> toolsUsed, String modelId,
                                           int inputTokens, int outputTokens) {
        return AgentStreamResponse.builder().eventType("done")
                .content(finalAnswer).iteration(iterationCount)
                .toolsUsed(toolsUsed).modelId(modelId)
                .inputTokens(inputTokens).outputTokens(outputTokens).build();
    }

    /** 心跳事件（审批等待期保活连接） */
    public static AgentStreamResponse ping() {
        return AgentStreamResponse.builder().eventType("ping").build();
    }

    public static AgentStreamResponse error(String message) {
        return AgentStreamResponse.builder().eventType("error").content(message).build();
    }

    // ==================== V2.10.0 R1：子 Agent 生命周期事件 ====================

    /**
     * 子 Agent 生命周期事件（subagent_started/subagent_running/subagent_completed/subagent_failed）。
     *
     * <p>向后兼容：仅新增 eventType 与新增字段，既有事件载荷不变。
     * content 复用：started/running 为 task 摘要，failed 为失败原因，completed 为空。</p>
     *
     * @param eventType      生命周期事件类型
     * @param runId          本次派发运行标识（每子任务独立）
     * @param workerAgentId  worker Agent 标识
     * @param childSessionId 子会话 ID
     * @param content        task 摘要 / 失败原因（可为 null）
     * @param startedAt      受理时间（epoch ms）
     * @param durationMs     执行时长（仅终态事件携带，非终态传 null）
     */
    public static AgentStreamResponse subAgentLifecycle(String eventType, String runId, String workerAgentId,
                                                        String childSessionId, String content,
                                                        Long startedAt, Long durationMs) {
        return AgentStreamResponse.builder().eventType(eventType)
                .runId(runId).workerAgentId(workerAgentId).childSessionId(childSessionId)
                .content(content).startedAt(startedAt).durationMs(durationMs).build();
    }
}
