package com.gewu.module.workflow.node;

import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.20.0/F-2.4：ifElse 节点——多分支路由器。
 */
class IfElseNodeHandlerTest {

    private final IfElseNodeHandler handler = new IfElseNodeHandler();

    private WorkflowNodeDef node(Object cases, Object elseVal) {
        WorkflowNodeDef n = new WorkflowNodeDef();
        n.setId("n-if");
        n.setType("ifElse");
        Map<String, Object> cfg = new LinkedHashMap<>();
        if (cases != null) cfg.put("cases", cases);
        if (elseVal != null) cfg.put("else", elseVal);
        n.setConfig(cfg);
        return n;
    }

    private Map<String, Object> branch(String when, Object output) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("when", when);
        m.put("output", output);
        return m;
    }

    @Test
    @DisplayName("type = ifElse")
    void typeIsIfElse() {
        assertEquals("ifElse", handler.type());
    }

    @Test
    @DisplayName("缺 cases → IllegalArgumentException")
    void missingCasesRejected() {
        var ctx = new WorkflowContext(Map.of("v", "x"));
        assertThrows(IllegalArgumentException.class,
                () -> handler.execute(new WorkflowNodeDef(), ctx));
    }

    @Test
    @DisplayName("cases 元素非对象 → IllegalArgumentException")
    void badCaseElementRejected() {
        var ctx = new WorkflowContext(Map.of("v", "x"));
        assertThrows(IllegalArgumentException.class,
                () -> handler.execute(node(List.of("not-a-map"), null), ctx));
    }

    @Test
    @DisplayName("多分支：按声明顺序取第一条为真")
    void firstTrueBranchWins() {
        var ctx = new WorkflowContext(Map.of("level", "vip"));
        Object cases = List.of(
                branch("{{level}} == 'vip'", "VIP专属回复"),
                branch("{{level}} == 'svip'", "SVIP专属回复"));
        assertEquals("VIP专属回复", handler.execute(node(cases, "默认"), ctx));
    }

    @Test
    @DisplayName("无命中 → else 兜底")
    void elseFallback() {
        var ctx = new WorkflowContext(Map.of("level", "normal"));
        Object cases = List.of(branch("{{level}} == 'vip'", "VIP"), branch("{{level}} == 'svip'", "SVIP"));
        assertEquals("默认", handler.execute(node(cases, "默认"), ctx));
    }

    @Test
    @DisplayName("无命中且无 else → null（引擎照常写上下文）")
    void noElseReturnsNull() {
        var ctx = new WorkflowContext(Map.of("level", "normal"));
        Object cases = List.of(branch("{{level}} == 'vip'", "VIP"));
        assertNull(handler.execute(node(cases, null), ctx));
    }

    @Test
    @DisplayName("命中分支缺 output → IllegalArgumentException")
    void hitBranchMissingOutputRejected() {
        var ctx = new WorkflowContext(Map.of("level", "vip"));
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("when", "{{level}} == 'vip'");
        assertThrows(IllegalArgumentException.class,
                () -> handler.execute(node(List.of(bad), "默认"), ctx));
    }

    @Test
    @DisplayName("与条件边联动：ifElse 输出可被下游边条件消费（端到端小图）")
    void outputFeedsDownstreamEdge() {
        var ctx = new WorkflowContext(Map.of("query", "hello"));
        Object cases = List.of(branch("{{query}} == 'hello'", "greet"));
        Object out = handler.execute(node(cases, "other"), ctx);
        ctx.set("route", out);
        // 下游条件边引用 {{route}}
        assertEquals("greet", ctx.render("{{route}}"));
    }
}
