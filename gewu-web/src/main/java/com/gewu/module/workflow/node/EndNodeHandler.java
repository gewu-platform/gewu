package com.gewu.module.workflow.node;

import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import org.springframework.stereotype.Component;

/**
 * end 节点：出口锚点（等价 langgraph4j END）。
 * 引擎遍历到该节点即结束，最终输出取「最后一个产出节点结果」或
 * config.outputKey 指定的上下文变量。
 */
@Component
public class EndNodeHandler implements WorkflowNodeHandler {

    @Override
    public String type() {
        return "end";
    }

    @Override
    public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
        return null;
    }
}
