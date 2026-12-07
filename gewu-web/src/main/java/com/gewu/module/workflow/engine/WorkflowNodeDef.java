package com.gewu.module.workflow.engine;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工作流节点定义（JSON 反序列化载体）。
 *
 * <p>借鉴 langgraph4j/ruoyi 的节点 Config POJO 模式：通用字段（id/type/outputKey）+
 * 自由 config Map（各节点处理器自行取值），新增节点类型零改引擎。</p>
 */
@Data
public class WorkflowNodeDef {

    /** 节点 ID（图内唯一） */
    private String id;

    /** 节点类型：start / llm / knowledgeRetrieval / end（首批，可扩展） */
    private String type;

    /** 输出写入上下文的键名（缺省 = 节点 id） */
    private String outputKey;

    /** 节点配置（各类型自定义：prompt/modelId/query/topK 等） */
    private Map<String, Object> config = new LinkedHashMap<>();

    /** 取配置字符串值 */
    public String cfgString(String key) {
        Object v = config.get(key);
        return v == null ? null : String.valueOf(v);
    }

    /** 取配置整数值（缺省返回默认值） */
    public int cfgInt(String key, int defaultValue) {
        Object v = config.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return v == null ? defaultValue : Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * V2.14.0：取配置字符串列表值（JSON 数组，如 knowledgeRetrieval 节点的 kbIds）。
     * 非 List 值（含 null）返回 null；List 内元素逐个转字符串，空白剔除。
     */
    @SuppressWarnings("unchecked")
    public java.util.List<String> cfgStringList(String key) {
        Object v = config.get(key);
        if (!(v instanceof java.util.List<?> list)) {
            return null;
        }
        return list.stream()
                .filter(java.util.Objects::nonNull)
                .map(String::valueOf)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
