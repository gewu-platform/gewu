package com.gewu.module.workflow.engine;

import lombok.Data;

/**
 * 工作流边定义（JSON 反序列化载体）。
 *
 * <p>condition 可选：形如 {@code {{mode}} == 'a'} 的轻量表达式，
 * 出边按声明顺序求值，第一个条件为空或为真的边被选中（等价 langgraph4j 条件边语义）。</p>
 */
@Data
public class WorkflowEdgeDef {

    /** 源节点 ID */
    private String source;

    /** 目标节点 ID */
    private String target;

    /** 条件表达式（可选；空 = 无条件边） */
    private String condition;
}
