package com.gewu.module.workflow.engine;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.HashMap;
import java.util.Map;

/**
 * 工作流执行上下文：节点间传值容器。
 *
 * <p>运行输入（input）与各节点输出（outputKey → 结果）统一存放在 vars 中，
 * 后继节点通过模板引用取值（与 langgraph4j 的 State 传值等价）。</p>
 *
 * <p>V2.19.0/F-2.2 变量系统升级（兼容旧语义）：</p>
 * <ul>
 *   <li>{@code {{key}}} —— 扁平键直引（既有语义，key=outputKey/节点 id/运行输入键）</li>
 *   <li>{@code {{$nodeId.output.sub}} —— 点分引用：首段命中节点槽位后沿 Map 层级下探
 *       （如 knowledgeRetrieval 输出 Map 的 hitCount/summary 字段）</li>
 *   <li>解析顺序：先整键精确匹配（兼容含点号的旧键），未命中且含点则走点分下探；
 *       仍不命中记 WARN（合法性诊断），渲染为空串（既有语义不变）</li>
 * </ul>
 */
@Slf4j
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
            String key = m.group(1);
            Object v = resolve(key);
            if (v == null && !vars.containsKey(key)) {
                // V2.19.0/F-2.2：合法性诊断——未命中引用记 WARN（变量名打错/上游节点缺输出可即时发现）
                log.warn("[F-2.2] 模板引用未命中：key={}（可用键：{}）", key, vars.keySet());
            }
            m.appendReplacement(sb, java.util.regex.Matcher
                    .quoteReplacement(v == null ? "" : String.valueOf(v)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 引用解析：先整键精确匹配（兼容含点号旧键）；未命中且含点 → 点分下探
     * （首段=节点槽位，其余沿 Map 层级取字段，如 knowledge.summary）。
     */
    private Object resolve(String key) {
        if (vars.containsKey(key)) {
            return vars.get(key);
        }
        if (!key.contains(".")) {
            return null;
        }
        String[] parts = key.split("\\.", 2);
        Object root = vars.get(parts[0]);
        if (!(root instanceof Map<?, ?> nodeOut)) {
            return null;
        }
        Object cur = nodeOut;
        for (String seg : parts[1].split("\\.")) {
            if (!(cur instanceof Map<?, ?> mv)) {
                return null;
            }
            cur = mv.get(seg);
            if (cur == null) {
                return null;
            }
        }
        return cur;
    }
}
