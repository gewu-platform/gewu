package com.gewu.module.workflow.node;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.agent.tools.ToolRegistry;
import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * V2.19.0/F-2.1：tool 节点——工作流复用 ToolRegistry 工具生态（Agent 工具同源）。
 *
 * <p>config：toolName（必填，桥接名，含 mcp_* 工具）/ args（可选，对象模板——值经
 * ctx.render 渲染后序列化为工具 arguments JSON）。执行走 ToolRegistry.execute 全语义：
 * 风险分级、沙箱路由、直执行审计一条不缺（与 Agent 工具调用同源，无旁路）。</p>
 *
 * <p>输出：工具结果字符串（写入 outputKey，下游 LLM 节点经模板引用）。</p>
 */
@Component
@RequiredArgsConstructor
public class ToolNodeHandler implements WorkflowNodeHandler {

    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String type() {
        return "tool";
    }

    @Override
    public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
        String toolName = node.cfgString("toolName");
        if (toolName == null || toolName.isBlank()) {
            throw new IllegalArgumentException("tool 节点 [" + node.getId() + "] 缺少 toolName 配置");
        }
        if (!toolRegistry.has(toolName)) {
            throw new IllegalArgumentException("tool 节点 [" + node.getId() + "] 引用了未注册工具: "
                    + toolName + "（可用：" + toolRegistry.getToolNames() + "）");
        }

        // args：对象模板——值经 ctx.render 渲染（支持 {{key}} 与 {{$nodeId.output}} 引用）
        Map<String, Object> rendered = new LinkedHashMap<>();
        Object argsCfg = node.getConfig().get("args");
        if (argsCfg instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                Object v = e.getValue();
                rendered.put(String.valueOf(e.getKey()),
                        v instanceof String s ? ctx.render(s) : v);
            }
        } else if (argsCfg instanceof String s && !s.isBlank()) {
            // 字符串模板形态：整体渲染后要求产出合法 JSON 对象
            String renderedJson = ctx.render(s);
            try {
                Map<?, ?> parsed = objectMapper.readValue(renderedJson, Map.class);
                rendered.putAll((Map<String, Object>) parsed);
            } catch (Exception e) {
                throw new IllegalArgumentException("tool 节点 [" + node.getId() + "] args 模板渲染后"
                        + "不是合法 JSON 对象: " + e.getMessage());
            }
        }

        String arguments;
        try {
            arguments = objectMapper.writeValueAsString(rendered);
        } catch (Exception e) {
            throw new IllegalArgumentException("tool 节点 [" + node.getId() + "] args 序列化失败: "
                    + e.getMessage());
        }

        ToolExecutionRequest request = ToolExecutionRequest.builder()
                .id(UUID.randomUUID().toString())
                .name(toolName)
                .arguments(arguments)
                .build();
        // 全语义执行（风险分级/沙箱路由/审计留档）——返回值为工具结果文本或带语义的错误文案
        return toolRegistry.execute(request);
    }
}
