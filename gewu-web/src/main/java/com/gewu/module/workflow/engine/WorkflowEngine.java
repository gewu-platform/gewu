package com.gewu.module.workflow.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.agent.dto.AgentStreamResponse;
import com.gewu.module.workflow.entity.WorkflowRuntimeEntity;
import com.gewu.module.workflow.entity.WorkflowRuntimeNodeEntity;
import com.gewu.module.workflow.mapper.WorkflowRuntimeMapper;
import com.gewu.module.workflow.mapper.WorkflowRuntimeNodeMapper;
import com.gewu.module.workflow.node.WorkflowNodeHandler;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 工作流执行引擎（V2.9.0 R2 极简自研图核心，取舍见 {@link WorkflowGraph} 类注释）。
 *
 * <p>遍历语义：从 start 节点起，每步执行当前节点处理器 → 输出写入上下文 outputKey →
 * 按 {@link WorkflowGraph#nextNodeId}（含条件边）取下一节点，直至 end 节点或无可用出边。
 * 节点间传值经 {@link WorkflowContext}（扁平 KV + {{key}} 模板）。</p>
 *
 * <p>留档：每次执行写 workflow_runtime 一行 + workflow_runtime_node 逐节点一行
 * （输入/输出/状态/耗时），旁路失败只 WARN 不阻断执行（与会话留档哲学一致）。</p>
 *
 * <p>事件：SSE 契约复用 agent 模块 {@link AgentStreamResponse}——
 * 节点开始 = action(toolName=节点id)，节点结束 = tool_result(content=输出摘要)，
 * 知识检索命中 = rag(ragHits)，终态 = done(content=最终输出)，异常 = error。</p>
 */
@Slf4j
public class WorkflowEngine {

    /** 防环护栏：最大执行步数（超出判定为图异常，终止执行） */
    private static final int MAX_STEPS = 100;
    /** 留档字段截断长度 */
    private static final int SNAPSHOT_MAX = 2000;

    private final Map<String, WorkflowNodeHandler> handlers;
    private final WorkflowRuntimeMapper runtimeMapper;
    private final WorkflowRuntimeNodeMapper nodeMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public WorkflowEngine(List<WorkflowNodeHandler> handlerList,
                          WorkflowRuntimeMapper runtimeMapper,
                          WorkflowRuntimeNodeMapper nodeMapper) {
        this.handlers = handlerList.stream()
                .collect(Collectors.toMap(WorkflowNodeHandler::type, h -> h));
        this.runtimeMapper = runtimeMapper;
        this.nodeMapper = nodeMapper;
    }

    /** 事件监听器（SSE 推送；测试可传 no-op） */
    public interface EventListener extends Consumer<AgentStreamResponse> {
    }

    /**
     * 执行工作流（阻塞至终态，兼容既有 3 参调用：runId 传 null）。
     *
     * @param graph    已校验的工作流图
     * @param input    运行输入（预置进上下文，如 {"query": "..."}）
     * @param listener 事件监听器，可为 null
     * @return 运行时留档行（含最终状态与输出）
     */
    public WorkflowRuntimeEntity run(WorkflowGraph graph, Map<String, Object> input,
                                     EventListener listener) {
        return run(graph, input, listener, null);
    }

    /**
     * 执行工作流（阻塞至终态），并把统一 trace runId 写入运行时留档。
     *
     * @param graph    已校验的工作流图
     * @param input    运行输入（预置进上下文，如 {"query": "..."}）
     * @param listener 事件监听器，可为 null
     * @param runId    统一 trace 标识（工作流 SSE / 调度触发生成；可为 null 保持旧调用兼容）
     * @return 运行时留档行（含最终状态与 runId）
     */
    public WorkflowRuntimeEntity run(WorkflowGraph graph, Map<String, Object> input,
                                     EventListener listener, String runId) {
        return run(graph, input, listener, runId, null);
    }

    /**
     * 执行工作流（阻塞至终态），写 runId 与触发用户留档。
     * P0/mid-06：triggeredBy 落 workflow_runtime.triggered_by，运行历史按用户隔离。
     *
     * @param triggeredBy 触发用户 ID（调度等系统触发传 null，历史行仅 ADMIN 可见）
     */
    public WorkflowRuntimeEntity run(WorkflowGraph graph, Map<String, Object> input,
                                     EventListener listener, String runId, Long triggeredBy) {
        WorkflowContext ctx = new WorkflowContext(input);
        WorkflowRuntimeEntity runtime = new WorkflowRuntimeEntity();
        runtime.setWorkflowId(graph.getId());
        runtime.setRunId(runId);
        runtime.setTriggeredBy(triggeredBy);
        runtime.setStatus("running");
        runtime.setInputJson(toJsonSafe(input));
        runtime.setStartTime(LocalDateTime.now());
        insertRuntimeQuietly(runtime);

        Object lastOutput = null;
        String error = null;
        WorkflowNodeDef current = graph.startNode();
        int step = 0;
        boolean nodeRecorded = false;

        try {
            while (current != null && ++step <= MAX_STEPS) {
                long nodeStart = System.currentTimeMillis();
                LocalDateTime nodeStartTime = LocalDateTime.now();
                nodeRecorded = false;
                send(listener, nodeAction(current, step));

                WorkflowNodeHandler handler = handlers.get(current.getType());
                if (handler == null) {
                    throw new IllegalStateException("未注册的节点类型: " + current.getType()
                            + "（节点 " + current.getId() + "）");
                }

                Object output = handler.execute(current, ctx);
                long durationMs = System.currentTimeMillis() - nodeStart;

                if (WorkflowGraph.TYPE_END.equals(current.getType())) {
                    insertNodeQuietly(runtime, current, "success", null, null,
                            nodeStartTime, durationMs, null);
                    nodeRecorded = true;
                    current = null;
                    break;
                }

                // 输出写入上下文（缺省键 = 节点 id），供下游模板/条件引用
                String outputKey = current.getOutputKey() != null && !current.getOutputKey().isBlank()
                        ? current.getOutputKey() : current.getId();
                ctx.set(outputKey, output);
                lastOutput = output;

                send(listener, AgentStreamResponse.toolResult(current.getId(),
                        summarize(output), step));
                if (output instanceof Map<?, ?> out && out.containsKey("hitCount")) {
                    // knowledgeRetrieval 语义：复用 agent 契约的 rag 事件上报命中数
                    send(listener, AgentStreamResponse.rag(((Number) out.get("hitCount")).intValue()));
                }
                insertNodeQuietly(runtime, current, "success", null, output,
                        nodeStartTime, durationMs, null);
                nodeRecorded = true;

                String nextId = graph.nextNodeId(current.getId(), ctx);
                if (nextId == null) {
                    throw new IllegalStateException("节点 [" + current.getId() + "] 没有可用出边"
                            + "（条件全部不满足或缺少边）");
                }
                current = graph.node(nextId);
            }
            if (step > MAX_STEPS) {
                throw new IllegalStateException("超过最大执行步数 " + MAX_STEPS + "（疑似环）");
            }
            runtime.setStatus("success");
            runtime.setOutputJson(toJsonSafe(lastOutput));
        } catch (Exception e) {
            log.warn("[R2] 工作流 [{}] 执行失败: {}", graph.getId(), e.getMessage());
            error = e.getMessage();
            runtime.setStatus("failed");
            runtime.setErrorMsg(error);
            send(listener, AgentStreamResponse.error(error));
            // 失败节点留档：仅在节点尚未记录成功时补一行（避免出边选择失败时重复留档）
            if (current != null) {
                insertNodeQuietly(runtime, current, "failed", null, null,
                        LocalDateTime.now(), 0L, error);
            }
        } finally {
            runtime.setEndTime(LocalDateTime.now());
            runtime.setDurationMs(Duration.between(runtime.getStartTime(), runtime.getEndTime()).toMillis());
            updateRuntimeQuietly(runtime);
        }

        if (runtime.getStatus().equals("success")) {
            send(listener, AgentStreamResponse.done(
                    lastOutput == null ? "" : String.valueOf(lastOutput), step,
                    List.of(), graph.getId()));
        }
        return runtime;
    }

    // ==================== 事件与留档（旁路失败不阻断） ====================

    private AgentStreamResponse nodeAction(WorkflowNodeDef node, int step) {
        return AgentStreamResponse.action(node.getId(), toJsonSafe(node.getConfig()), step);
    }

    private String summarize(Object output) {
        if (output == null) {
            return "";
        }
        if (output instanceof Map<?, ?> out && out.containsKey("summary")) {
            return String.valueOf(out.get("summary"));
        }
        String s = String.valueOf(output);
        return s.length() > 500 ? s.substring(0, 500) : s;
    }

    private void send(EventListener listener, AgentStreamResponse event) {
        if (listener != null) {
            try {
                listener.accept(event);
            } catch (Exception e) {
                log.warn("[R2] 事件监听器异常（不阻断执行）：{}", e.getMessage());
            }
        }
    }

    private void insertRuntimeQuietly(WorkflowRuntimeEntity runtime) {
        try {
            runtimeMapper.insert(runtime);
        } catch (Exception e) {
            log.warn("[R2] workflow_runtime 留档失败（不阻断执行）：{}", e.getMessage());
        }
    }

    private void updateRuntimeQuietly(WorkflowRuntimeEntity runtime) {
        try {
            runtimeMapper.updateById(runtime);
        } catch (Exception e) {
            log.warn("[R2] workflow_runtime 终态回写失败（不阻断执行）：{}", e.getMessage());
        }
    }

    private void insertNodeQuietly(WorkflowRuntimeEntity runtime, WorkflowNodeDef node, String status,
                                   Object input, Object output, LocalDateTime startTime,
                                   long durationMs, String error) {
        try {
            WorkflowRuntimeNodeEntity row = new WorkflowRuntimeNodeEntity();
            row.setRuntimeId(runtime.getId());
            row.setNodeId(node.getId());
            row.setNodeType(node.getType());
            row.setStatus(status);
            row.setInputJson(toJsonSafe(input));
            row.setOutputJson(truncate(toJsonSafe(output)));
            row.setErrorMsg(error);
            row.setStartTime(startTime);
            row.setEndTime(LocalDateTime.now());
            row.setDurationMs(durationMs);
            nodeMapper.insert(row);
        } catch (Exception e) {
            log.warn("[R2] workflow_runtime_node 留档失败（不阻断执行）：{}", e.getMessage());
        }
    }

    private String toJsonSafe(Object o) {
        if (o == null) {
            return null;
        }
        try {
            return truncate(objectMapper.writeValueAsString(o));
        } catch (Exception e) {
            return String.valueOf(o);
        }
    }

    private String truncate(String s) {
        if (s == null || s.length() <= SNAPSHOT_MAX) {
            return s;
        }
        return s.substring(0, SNAPSHOT_MAX);
    }
}
