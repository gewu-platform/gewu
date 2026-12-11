package com.gewu.module.workflow.controller;

import com.gewu.common.BizException;
import com.gewu.common.R;
import com.gewu.module.workflow.dto.WorkflowRunRequest;
import com.gewu.module.workflow.engine.WorkflowEngine;
import com.gewu.module.workflow.engine.WorkflowGraph;
import com.gewu.module.workflow.mapper.WorkflowRuntimeMapper;
import com.gewu.module.workflow.mapper.WorkflowRuntimeNodeMapper;
import com.gewu.module.workflow.node.EndNodeHandler;
import com.gewu.module.workflow.node.KnowledgeRetrievalNodeHandler;
import com.gewu.module.workflow.node.LlmNodeHandler;
import com.gewu.module.workflow.node.StartNodeHandler;
import com.gewu.module.workflow.service.WorkflowDefinitionRegistry;
import com.gewu.module.workflow.service.WorkflowRuntimeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流 REST API（V2.9.0 R2，/api/workflow）。
 *
 * <p>SSE 事件契约复用 agent 模块 AgentStreamResponse
 * （eventType: action/tool_result/rag/done/error + iteration 步序），
 * SSE 实现对齐 AgentChatController：SseEmitter 直写 + 后台线程逐事件推送
 * （Flux 返回会被 MVC 整体缓冲，不得回退）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/workflow")
@RequiredArgsConstructor
public class WorkflowController {

    private final WorkflowDefinitionRegistry definitionRegistry;
    private final WorkflowRuntimeService runtimeService;
    private final WorkflowRuntimeMapper runtimeMapper;
    private final WorkflowRuntimeNodeMapper runtimeNodeMapper;
    private final LlmNodeHandler llmNodeHandler;
    private final KnowledgeRetrievalNodeHandler knowledgeRetrievalNodeHandler;
    private final StartNodeHandler startNodeHandler;
    private final EndNodeHandler endNodeHandler;
    /** P0/sec-06：工作流含 LLM 节点，纳入配额闸门 */
    private final com.gewu.module.monitor.service.UsageQuotaService usageQuotaService;

    /** 引擎组装（新节点类型实现 SPI 后在处理器列表中注册即生效，零改引擎） */
    private WorkflowEngine engine() {
        return new WorkflowEngine(
                List.of(startNodeHandler, llmNodeHandler, knowledgeRetrievalNodeHandler, endNodeHandler),
                runtimeMapper, runtimeNodeMapper);
    }

    /**
     * 运行工作流（SSE）：事件契约同 agent 对话流。
     */
    @PostMapping(value = "/{id}/run", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter run(@PathVariable String id, @RequestBody WorkflowRunRequest request) {
        // P0/sec-06：工作流运行是 LLM 入口，统一配额闸门（超限 429）
        // P0/mid-06：userId 必须在请求线程解析——boundedElastic 调度后 SecurityContext(ThreadLocal) 不传播
        final Long actorId = usageQuotaService.resolveCurrentUserId();
        usageQuotaService.checkQuota(actorId);
        WorkflowGraph graph = definitionRegistry.get(id);
        if (graph == null) {
            throw new BizException(404, "工作流定义不存在: " + id);
        }
        WorkflowEngine engine = engine();
        Map<String, Object> input = request.getInput();
        String runId = UUID.randomUUID().toString();

        SseEmitter emitter = new SseEmitter(300_000L);
        // 后台线程执行（对齐 AgentChatController）：请求线程先 return emitter，
        // 引擎在 boundedElastic 上逐事件 send，避免事件被 MVC 缓存后一次性冲出
        Schedulers.boundedElastic().schedule(() -> {
            try {
                engine.run(graph, input, event -> {
                    try {
                        // 统一 trace runId 随每个 SSE 事件下发（DTO 已有 runId 字段，最小改动）
                        event.setRunId(runId);
                        emitter.send(SseEmitter.event().data(event));
                    } catch (Exception e) {
                        log.warn("SSE 发送失败（客户端断开）：{}", e.getMessage());
                    }
                }, runId, actorId);
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }

    /** 工作流定义列表 */
    @GetMapping
    public R<List<WorkflowGraph>> list() {
        return R.success(definitionRegistry.list());
    }

    /** 工作流定义详情（JSON 结构） */
    @GetMapping("/{id}")
    public R<WorkflowGraph> detail(@PathVariable String id) {
        WorkflowGraph graph = definitionRegistry.get(id);
        if (graph == null) {
            throw new BizException(404, "工作流定义不存在: " + id);
        }
        return R.success(graph);
    }

    /** 运行历史（默认最新 50 条，可选 workflowId 过滤）。P0/mid-06：非管理员仅可见自己的运行 */
    @GetMapping("/runs")
    public R<List<?>> runs(@RequestParam(required = false) String workflowId,
                           @RequestParam(defaultValue = "50") int limit) {
        if (usageQuotaService.isCurrentUserAdmin()) {
            return R.success(runtimeService.listRuns(workflowId, limit));
        }
        Long userId = usageQuotaService.resolveCurrentUserId();
        return R.success(runtimeService.listRunsByUser(workflowId, userId, limit));
    }

    /** 运行详情（含逐节点轨迹） */
    @GetMapping("/runs/{runtimeId}")
    public R<Map<String, Object>> runDetail(@PathVariable Long runtimeId) {
        var run = runtimeService.getRun(runtimeId);
        if (run == null) {
            throw new BizException(404, "运行记录不存在: " + runtimeId);
        }
        return R.success(Map.of(
                "runtime", run,
                "nodes", runtimeService.listRunNodes(runtimeId)));
    }
}
