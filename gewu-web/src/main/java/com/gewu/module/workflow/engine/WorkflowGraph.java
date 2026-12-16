package com.gewu.module.workflow.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简自研图引擎核心（V2.9.0 R2 取舍说明）：
 *
 * <p>原计划引入 {@code org.bsc.langgraph4j:langgraph4j-core}（与 langchain4j 同生态），
 * 但离线环境本地 Maven 仓无该构件、{@code mvn -o dependency:get} 无法获取，
 * 故按规划降级为约 200 行内自研实现，保留等价语义：
 * 节点/边声明式定义（JSON）、START/END 锚点、顺序/条件分支遍历、状态（上下文）传值。
 * 并行分支与 checkpoint 恢复为后续版本增强点；届时若依赖可在线获取，可平移替换，
 * 本类的对外语义（JSON 定义格式 + 遍历行为）即迁移契约。</p>
 */
@Getter
public class WorkflowGraph {

    public static final String TYPE_START = "start";
    public static final String TYPE_END = "end";

    private String id;
    private String name;
    private List<WorkflowNodeDef> nodes = new ArrayList<>();
    private List<WorkflowEdgeDef> edges = new ArrayList<>();

    private final Map<String, WorkflowNodeDef> nodeById = new HashMap<>();
    private final Map<String, List<WorkflowEdgeDef>> edgesBySource = new HashMap<>();

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** JSON 字符串 → 图（含结构校验） */
    public static WorkflowGraph fromJson(String json) {
        try {
            WorkflowGraph g = MAPPER.readValue(json, WorkflowGraph.class);
            g.validate();
            return g;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("工作流定义解析失败: " + e.getMessage(), e);
        }
    }

    /** 结构校验：唯一 start、至少一个 end、节点 ID 唯一、边引用合法 */
    public void validate() {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("工作流定义缺少 id");
        }
        long starts = nodes.stream().filter(n -> TYPE_START.equals(n.getType())).count();
        if (starts != 1) {
            throw new IllegalArgumentException("工作流 [" + id + "] 必须有且仅有一个 start 节点，当前 " + starts);
        }
        if (nodes.stream().noneMatch(n -> TYPE_END.equals(n.getType()))) {
            throw new IllegalArgumentException("工作流 [" + id + "] 缺少 end 节点");
        }
        for (WorkflowNodeDef n : nodes) {
            if (n.getId() == null || n.getId().isBlank() || n.getType() == null || n.getType().isBlank()) {
                throw new IllegalArgumentException("工作流 [" + id + "] 存在缺少 id/type 的节点");
            }
            if (nodeById.put(n.getId(), n) != null) {
                throw new IllegalArgumentException("工作流 [" + id + "] 节点 ID 重复: " + n.getId());
            }
        }
        for (WorkflowEdgeDef e : edges) {
            if (!nodeById.containsKey(e.getSource()) || !nodeById.containsKey(e.getTarget())) {
                throw new IllegalArgumentException("工作流 [" + id + "] 边引用了不存在的节点: "
                        + e.getSource() + " -> " + e.getTarget());
            }
            edgesBySource.computeIfAbsent(e.getSource(), k -> new ArrayList<>()).add(e);
        }
    }

    /** 入口节点（start） */
    public WorkflowNodeDef startNode() {
        return nodes.stream().filter(n -> TYPE_START.equals(n.getType())).findFirst().orElseThrow();
    }

    /** 按 ID 取节点定义（不存在返回 null） */
    public WorkflowNodeDef node(String id) {
        return nodeById.get(id);
    }

    /**
     * 出边选择：按声明顺序求值条件，第一条无条件或条件为真的边；
     * 全部不满足返回 null（引擎判定为无可用出边错误）。
     * 等价 langgraph4j 条件边（edge action 返回目标）语义的最简形态。
     */
    public String nextNodeId(String sourceNodeId, WorkflowContext ctx) {
        List<WorkflowEdgeDef> outs = edgesBySource.get(sourceNodeId);
        if (outs == null) {
            return null;
        }
        for (WorkflowEdgeDef e : outs) {
            if (e.getCondition() == null || e.getCondition().isBlank()
                    || evalCondition(e.getCondition(), ctx)) {
                return e.getTarget();
            }
        }
        return null;
    }

    /**
     * 条件求值：模板渲染后支持 {@code ==} / {@code !=} 字符串比较，
     * 右侧可带单/双引号；其余形式视为 false（不静默放行）。
     * V2.20.0/F-2.4：提升为 public——ifElse 节点复用同一条件语义，避免两套求值器漂移。
     */
    public static boolean evalCondition(String condition, WorkflowContext ctx) {
        String rendered = ctx.render(condition).trim();
        int idx = rendered.indexOf("==");
        if (idx > 0) {
            return stripQuotes(rendered.substring(0, idx))
                    .equals(stripQuotes(rendered.substring(idx + 2)));
        }
        idx = rendered.indexOf("!=");
        if (idx > 0) {
            return !stripQuotes(rendered.substring(0, idx))
                    .equals(stripQuotes(rendered.substring(idx + 2)));
        }
        return false;
    }

    private static String stripQuotes(String s) {
        String t = s.trim();
        if (t.length() >= 2 && ((t.startsWith("'") && t.endsWith("'"))
                || (t.startsWith("\"") && t.endsWith("\"")))) {
            return t.substring(1, t.length() - 1).trim();
        }
        return t;
    }
}
