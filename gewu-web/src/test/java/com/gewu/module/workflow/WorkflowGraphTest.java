package com.gewu.module.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.workflow.engine.WorkflowEdgeDef;
import com.gewu.module.workflow.engine.WorkflowGraph;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V2.9.0 R2：极简图引擎核心单测——JSON 解析校验 + 模板渲染 + 条件求值。
 */
class WorkflowGraphTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static String graphJson(String nodesJson, String edgesJson) {
        return """
                {"id":"t","name":"测试流","nodes":%s,"edges":%s}
                """.formatted(nodesJson, edgesJson);
    }

    @Test
    void 合法定义解析并建立索引() {
        WorkflowGraph g = WorkflowGraph.fromJson(graphJson(
                """
                [{"id":"s","type":"start"},{"id":"a","type":"llm"},{"id":"e","type":"end"}]
                """,
                """
                [{"source":"s","target":"a"},{"source":"a","target":"e"}]
                """));

        assertThat(g.getId()).isEqualTo("t");
        assertThat(g.startNode().getId()).isEqualTo("s");
        assertThat(g.node("a").getType()).isEqualTo("llm");
        assertThat(g.nextNodeId("s", new com.gewu.module.workflow.engine.WorkflowContext(java.util.Map.of())))
                .isEqualTo("a");
    }

    @Test
    void 缺少start节点拒绝解析() {
        assertThatThrownBy(() -> WorkflowGraph.fromJson(graphJson(
                """
                [{"id":"a","type":"llm"},{"id":"e","type":"end"}]
                """, "[{\"source\":\"a\",\"target\":\"e\"}]")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("start");
    }

    @Test
    void 边引用不存在节点拒绝解析() {
        assertThatThrownBy(() -> WorkflowGraph.fromJson(graphJson(
                """
                [{"id":"s","type":"start"},{"id":"e","type":"end"}]
                """, "[{\"source\":\"s\",\"target\":\"ghost\"}]")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ghost");
    }

    @Test
    void 节点ID重复拒绝解析() {
        assertThatThrownBy(() -> WorkflowGraph.fromJson(graphJson(
                """
                [{"id":"s","type":"start"},{"id":"s","type":"llm"},{"id":"e","type":"end"}]
                """, "[]")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("重复");
    }

    @Test
    void 条件边按声明顺序取首个满足项_全不满足返回null() {
        WorkflowGraph g = WorkflowGraph.fromJson(graphJson(
                """
                [{"id":"s","type":"start"},{"id":"a","type":"llm"},{"id":"b","type":"llm"},{"id":"e","type":"end"}]
                """,
                """
                [{"source":"s","target":"a","condition":"{{mode}} == 'x'"},
                 {"source":"s","target":"b","condition":"{{mode}} == 'y'"},
                 {"source":"a","target":"e"},{"source":"b","target":"e"}]
                """));
        var ctx = new com.gewu.module.workflow.engine.WorkflowContext(java.util.Map.of("mode", "y"));

        assertThat(g.nextNodeId("s", ctx)).isEqualTo("b");

        ctx.set("mode", "z");
        assertThat(g.nextNodeId("s", ctx)).isNull();
    }

    @Test
    void 条件求值支持等值与不等值() throws Exception {
        var ctx = new com.gewu.module.workflow.engine.WorkflowContext(java.util.Map.of("v", "abc"));
        var m = WorkflowGraph.class.getDeclaredMethod("evalCondition", String.class,
                com.gewu.module.workflow.engine.WorkflowContext.class);
        m.setAccessible(true);

        assertThat((boolean) m.invoke(null, "{{v}} == 'abc'", ctx)).isTrue();
        assertThat((boolean) m.invoke(null, "{{v}} == \"abc\"", ctx)).isTrue();
        assertThat((boolean) m.invoke(null, "{{v}} != 'xyz'", ctx)).isTrue();
        assertThat((boolean) m.invoke(null, "{{v}} == 'xyz'", ctx)).isFalse();
        assertThat((boolean) m.invoke(null, "缺少比较符", ctx)).isFalse();
    }

    @Test
    void 上下文模板渲染替换键值与空值() {
        var ctx = new com.gewu.module.workflow.engine.WorkflowContext(java.util.Map.of("query", "格物"));
        assertThat(ctx.render("问题：{{query}}？")).isEqualTo("问题：格物？");
        assertThat(ctx.render("缺失：{{absent}}！")).isEqualTo("缺失：！");
        assertThat(ctx.render("字面量 {{query}} 保留")).isEqualTo("字面量 格物 保留");
    }

    @Test
    void 边定义默认无条件() {
        WorkflowEdgeDef e = MAPPER.convertValue(java.util.Map.of("source", "a", "target", "b"),
                WorkflowEdgeDef.class);
        assertThat(e.getCondition()).isNull();
    }
}
