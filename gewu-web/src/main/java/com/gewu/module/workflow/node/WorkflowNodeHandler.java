package com.gewu.module.workflow.node;

import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;

/**
 * 工作流节点处理器 SPI（借鉴 ruoyi AbstractWfNode 模式的接口化收敛）：
 *
 * <p>新增节点类型 = 新增一个本接口实现（Spring @Component 即注册），零改引擎。
 * {@code execute} 返回值写入节点 outputKey 对应的上下文槽位。</p>
 */
public interface WorkflowNodeHandler {

    /** 处理的节点类型（与定义 JSON 中 type 对应） */
    String type();

    /**
     * 执行节点。
     *
     * @param node 节点定义（config 取参）
     * @param ctx  执行上下文（读 {{key}} 模板变量，输出由引擎写入 outputKey）
     * @return 节点输出（可为 null；end/start 节点通常返回 null）
     */
    Object execute(WorkflowNodeDef node, WorkflowContext ctx);
}
