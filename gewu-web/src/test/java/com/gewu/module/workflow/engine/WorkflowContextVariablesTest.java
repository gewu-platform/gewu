package com.gewu.module.workflow.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.19.0/F-2.2：变量系统升级——点分引用（{{$nodeId.output.sub}}）+ 未知引用诊断 + 旧语义兼容。
 */
class WorkflowContextVariablesTest {

    @Test
    @DisplayName("旧语义兼容：扁平 {{key}} 直引")
    void legacyFlatKeyStillWorks() {
        WorkflowContext ctx = new WorkflowContext(Map.of("query", "你好"));
        ctx.set("knowledge", List.of("a"));
        assertEquals("你好", ctx.render("{{query}}"));
        assertTrue(ctx.render("{{knowledge}}").contains("a"));
    }

    @Test
    @DisplayName("点分引用：{{$nodeId.output.sub}} 沿 Map 层级下探")
    void dottedReferenceResolves() {
        WorkflowContext ctx = new WorkflowContext(Map.of("query", "x"));
        ctx.set("knowledge", Map.of("summary", "检索摘要", "hitCount", 3));
        ctx.set("llm", Map.of("output", Map.of("text", "模型回答")));

        assertEquals("检索摘要", ctx.render("{{knowledge.summary}}"));
        assertEquals("3", ctx.render("{{knowledge.hitCount}}"));
        assertEquals("模型回答", ctx.render("{{llm.output.text}}"));
    }

    @Test
    @DisplayName("解析顺序：整键精确匹配优先于点分下探（兼容含点号旧键）")
    void exactKeyWinsOverDotted() {
        WorkflowContext ctx = new WorkflowContext(Map.of("query", "x"));
        // 旧键可以带点号（如 input 里的 "a.b"）
        ctx.set("a.b", "旧键值");
        ctx.set("a", Map.of("b", "新点分值"));
        assertEquals("旧键值", ctx.render("{{a.b}}"), "整键精确匹配优先");
    }

    @Test
    @DisplayName("点分下探：中间层不存在 → 渲染空串（不抛异常）")
    void dottedMidPathMissingRendersEmpty() {
        WorkflowContext ctx = new WorkflowContext(Map.of("query", "x"));
        ctx.set("node", "字符串输出而非Map");
        assertEquals("", ctx.render("{{node.output}}"));
        assertEquals("", ctx.render("{{node.a.b}}"));
    }

    @Test
    @DisplayName("未知引用：渲染空串（既有语义不变）")
    void unknownRefRendersEmpty() {
        WorkflowContext ctx = new WorkflowContext(Map.of("query", "x"));
        assertEquals("", ctx.render("{{no-such-key}}"));
    }

    @Test
    @DisplayName("混合模板：同串内扁平与点分引用共存")
    void mixedTemplateWorks() {
        WorkflowContext ctx = new WorkflowContext(Map.of("query", "问题"));
        ctx.set("knowledge", Map.of("summary", "摘要内容"));
        String out = ctx.render("问题：{{query}}\n资料：{{knowledge.summary}}");
        assertEquals("问题：问题\n资料：摘要内容", out);
    }
}
