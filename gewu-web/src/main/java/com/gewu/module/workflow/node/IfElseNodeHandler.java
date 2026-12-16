package com.gewu.module.workflow.node;

import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowGraph;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * V2.20.0/F-2.4：ifElse 节点——多分支路由器。
 *
 * <p>config：cases（有序条件列表，[{when, output}]）/ else（兜底输出，可选缺省 null）。
 * 按声明顺序求值，返回第一条为真的 output（多分支语义），无命中返回 else。</p>
 *
 * <p>输出写入上下文（缺省键 = 节点 id），下游条件边 {@code {{nodeId}} == '分支名'} 消费——
 * 路由机制统一走边条件，节点只做「多分支条件求值」，不改图遍历。</p>
 */
@Component
public class IfElseNodeHandler implements WorkflowNodeHandler {

    @Override
    public String type() {
        return "ifElse";
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
        Object raw = node.getConfig().get("cases");
        if (!(raw instanceof List<?> cases) || cases.isEmpty()) {
            throw new IllegalArgumentException("ifElse 节点 [" + node.getId() + "] 缺少 cases 配置");
        }
        for (Object item : cases) {
            if (!(item instanceof Map<?, ?> branch)) {
                throw new IllegalArgumentException("ifElse 节点 [" + node.getId() + "] cases 元素须为 {when,output} 对象");
            }
            Object when = branch.get("when");
            if (when instanceof String cond && WorkflowGraph.evalCondition(cond, ctx)) {
                Object out = branch.get("output");
                if (out == null) {
                    throw new IllegalArgumentException("ifElse 节点 [" + node.getId()
                            + "] 命中分支缺少 output 值（when=" + cond + "）");
                }
                return out;
            }
        }
        return node.getConfig().get("else");
    }
}
