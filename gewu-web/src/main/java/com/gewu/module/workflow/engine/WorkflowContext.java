package com.gewu.module.workflow.engine;

import lombok.Getter;

import java.util.HashMap;
import java.util.Map;

/**
 * 工作流执行上下文：节点间传值容器。
 *
 * <p>运行输入（input）与各节点输出（outputKey → 结果）统一存放在 vars 中，
 * 后继节点通过 {@code {{key}}} 模板引用取值（与 langgraph4j 的 State 传值等价，
 * 语义收敛为扁平 KV，满足首批节点顺序/分支遍历需要）。</p>
 */
public class WorkflowContext {

    @Getter
    private final Map<String, Object> vars = new HashMap<>();

    public WorkflowContext(Map<String, Object> input) {
        if (input != null) {
            vars.putAll(input);
        }
    }

    public void set(String key, Object value) {
        if (key != null && !key.isBlank()) {
            vars.put(key, value);
        }
    }

    public Object get(String key) {
        return vars.get(key);
    }

    /**
     * 模板渲染：将 {@code {{key}}} / {@code {{ key }}} 替换为 vars 中对应值的字符串形式
     * （null 渲染为空串）。供 prompt/query/condition 共用。
     */
    public String render(String template) {
        if (template == null) {
            return "";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\{\\{\\s*([\\w.\\-]+)\\s*}}").matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Object v = vars.get(m.group(1));
            m.appendReplacement(sb, java.util.regex.Matcher
                    .quoteReplacement(v == null ? "" : String.valueOf(v)));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
