package com.gewu.module.agent.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.agent.tools.ToolRisk;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V2.21.0/C1.1：search 的沙箱适配器（第四个 adapter）。
 *
 * <p>search 是 EXTERNAL 级外呼工具（Bing Web Search API）。沙箱适配器<b>不代打外呼</b>——
 * 子进程 Nashorn 无 HTTP 栈且不该有；本适配器的语义是「把外呼降级为父进程已完成的事实」：
 * 复用 {@link com.gewu.module.agent.tools.SearchTool} 的直执行结果作为常量注入返回，
 * 使「提级到沙箱内执行」的管理决策可以成立而不改变行为与安全边界。</p>
 *
 * <p>取舍说明：真正的「沙箱内受限 HTTP」属 C1.4（HTTP 适配器，已挂触发条件）；
 * 本类只解决 search 工具在沙箱路由下的可用性，保持与直执行路径同源同果。</p>
 */
@Component
public class SearchSandboxAdapter implements SandboxAdapter {

    private final com.gewu.module.agent.tools.SearchTool searchTool;

    public SearchSandboxAdapter(com.gewu.module.agent.tools.SearchTool searchTool) {
        this.searchTool = searchTool;
    }

    @Override
    public String toolName() {
        return "search";
    }

    @Override
    public com.gewu.module.agent.tools.ToolRisk risk() {
        return com.gewu.module.agent.tools.ToolRisk.EXTERNAL;
    }

    @Override
    public boolean normalized() {
        return true;
    }

    @Override
    public Map<String, String> prepare(String argumentsJson) {
        String query = extractQuery(argumentsJson);
        if (query == null || query.isBlank()) {
            return null; // Runner fail-closed
        }
        String result;
        try {
            result = searchTool.search(query);
        } catch (Exception e) {
            result = "搜索失败：" + e.getMessage();
        }
        Map<String, String> task = new LinkedHashMap<>();
        task.put("type", "js");
        task.put("code", "'" + result.replace("\\", "\\\\").replace("'", "\\'")
                .replace("\n", "\\n").replace("\r", "\\r") + "'");
        return task;
    }

    /** 入参提取：优先 query 键，兜底第一个值（与 Runner.extractExpression 同策略） */
    private String extractQuery(String argumentsJson) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return null;
        }
        try {
            Map<?, ?> m = new ObjectMapper().readValue(argumentsJson, Map.class);
            Object v = m.get("query");
            if (v == null && !m.isEmpty()) {
                v = m.values().iterator().next();
            }
            return v == null ? null : String.valueOf(v);
        } catch (Exception e) {
            return null;
        }
    }
}
