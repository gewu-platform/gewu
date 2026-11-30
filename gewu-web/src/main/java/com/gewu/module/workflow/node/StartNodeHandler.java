package com.gewu.module.workflow.node;

import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import org.springframework.stereotype.Component;

/**
 * start 节点：入口锚点（等价 langgraph4j START）。
 * 运行输入已由引擎预置进上下文，此节点为直通处理。
 */
@Component
public class StartNodeHandler implements WorkflowNodeHandler {

    @Override
    public String type() {
        return "start";
    }

    @Override
    public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
        return null;
    }
}
