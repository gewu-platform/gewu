package com.gewu.module.workflow.node;

import com.gewu.module.agent.tools.ToolRegistry;
import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.lenient;

/**
 * V2.19.0/F-2.1：tool 节点——工作流复用 ToolRegistry 工具生态。
 */
class ToolNodeHandlerTest {

    private ToolRegistry registry;
    private ToolNodeHandler handler;

    @BeforeEach
    void setUp() {
        registry = mock(ToolRegistry.class);
        handler = new ToolNodeHandler(registry);
    }

    /** cfg 直构：toolName + args（对象 Map 或字符串模板） */
    private WorkflowNodeDef node(String toolName, Object args) {
        WorkflowNodeDef n = new WorkflowNodeDef();
        n.setId("n-tool");
        n.setType("tool");
        Map<String, Object> cfg = new LinkedHashMap<>();
        if (toolName != null) cfg.put("toolName", toolName);
        if (args != null) cfg.put("args", args);
        n.setConfig(cfg);
        return n;
    }

    @Test
    @DisplayName("type = tool")
    void typeIsTool() {
        assertEquals("tool", handler.type());
    }

    @Test
    @DisplayName("缺 toolName → IllegalArgumentException")
    void missingToolNameRejected() {
        var ctx = new WorkflowContext(Map.of("query", "1+1"));
        assertThrows(IllegalArgumentException.class,
                () -> handler.execute(node(null, Map.of()), ctx));
    }

    @Test
    @DisplayName("引用未注册工具 → IllegalArgumentException")
    void unknownToolRejected() {
        when(registry.has("no-such")).thenReturn(false);
        var ctx = new WorkflowContext(Map.of("query", "1+1"));
        var e = assertThrows(IllegalArgumentException.class,
                () -> handler.execute(node("no-such", Map.of()), ctx));
        assertTrue(e.getMessage().contains("未注册工具"));
    }

    @Test
    @DisplayName("正常执行：args 对象模板渲染后透传 ToolRegistry.execute（全语义）")
    void executesViaRegistry() {
        when(registry.has("calculator")).thenReturn(true);
        when(registry.execute(any(ToolExecutionRequest.class))).thenReturn("2");
        var ctx = new WorkflowContext(Map.of("query", "1+1"));

        Object out = handler.execute(node("calculator", Map.of("arg0", "{{query}}")), ctx);

        assertEquals("2", out);
        var captor = org.mockito.ArgumentCaptor.forClass(ToolExecutionRequest.class);
        verify(registry).execute(captor.capture());
        assertEquals("calculator", captor.getValue().name());
        assertTrue(captor.getValue().arguments().contains("\"1+1\""),
                "模板渲染后的 args 应包含渲染值");
    }

    @Test
    @DisplayName("args 字符串模板形态：整体渲染后解析为 JSON 对象")
    void stringTemplateArgsParsed() {
        when(registry.has("search")).thenReturn(true);
        when(registry.execute(any(ToolExecutionRequest.class))).thenReturn("ok");
        var ctx = new WorkflowContext(Map.of("q", "格物"));

        handler.execute(node("search", "{\"query\": \"{{q}}\"}"), ctx);

        var captor = org.mockito.ArgumentCaptor.forClass(ToolExecutionRequest.class);
        verify(registry).execute(captor.capture());
        assertTrue(captor.getValue().arguments().contains("格物"));
    }

    @Test
    @DisplayName("args 字符串模板渲染后非 JSON → IllegalArgumentException")
    void badJsonTemplateRejected() {
        when(registry.has("search")).thenReturn(true);
        var ctx = new WorkflowContext(Map.of("q", "not json"));
        assertThrows(IllegalArgumentException.class,
                () -> handler.execute(node("search", "not-json-template"), ctx));
    }

    @Test
    @DisplayName("MCP 熔断文案直通下游（工具结果原样返回）")
    void resultPassesThrough() {
        lenient().when(registry.has("mcp_ext_fetch")).thenReturn(true);
        lenient().when(registry.execute(any(ToolExecutionRequest.class)))
                .thenReturn("[MCP] server 'ext' 熔断中（连续失败达阈值），本次调用未发起。");
        var ctx = new WorkflowContext(Map.of());

        Object out = handler.execute(node("mcp_ext_fetch", Map.of()), ctx);
        assertTrue(String.valueOf(out).contains("熔断中"), "MCP 熔断文案直通下游");
    }
}
