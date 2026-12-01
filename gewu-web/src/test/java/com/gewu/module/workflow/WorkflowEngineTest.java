package com.gewu.module.workflow;

import com.gewu.module.agent.dto.AgentStreamResponse;
import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowEngine;
import com.gewu.module.workflow.engine.WorkflowGraph;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import com.gewu.module.workflow.entity.WorkflowRuntimeEntity;
import com.gewu.module.workflow.entity.WorkflowRuntimeNodeEntity;
import com.gewu.module.workflow.mapper.WorkflowRuntimeMapper;
import com.gewu.module.workflow.mapper.WorkflowRuntimeNodeMapper;
import com.gewu.module.workflow.node.WorkflowNodeHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.9.0 R2：执行引擎单测——线性遍历 / 条件分支 / 失败路径 / 双表留档。
 * 节点处理器用假实现替换（llm/knowledgeRetrieval 真实实现依赖外部服务，单测不触碰）。
 */
class WorkflowEngineTest {

    private WorkflowRuntimeMapper runtimeMapper;
    private WorkflowRuntimeNodeMapper nodeMapper;
    private WorkflowEngine engine;
    private List<AgentStreamResponse> events;

    /** 假 llm 节点：渲染 prompt 后返回拼接结果（模拟模型输出） */
    private static final WorkflowNodeHandler FAKE_LLM = new WorkflowNodeHandler() {
        @Override
        public String type() {
            return "llm";
        }

        @Override
        public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
            return "LLM<" + ctx.render(node.cfgString("prompt")) + ">";
        }
    };

    /** 假检索节点：返回含 hitCount 的 Map（触发 rag 事件语义） */
    private static final WorkflowNodeHandler FAKE_RETRIEVAL = new WorkflowNodeHandler() {
        @Override
        public String type() {
            return "knowledgeRetrieval";
        }

        @Override
        public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
            return Map.of("hits", List.of("片段A"), "summary", "片段A内容", "hitCount", 2);
        }
    };

    private static WorkflowGraph graph(String nodesJson, String edgesJson) {
        return WorkflowGraph.fromJson("""
                {"id":"wf-test","name":"测试流","nodes":%s,"edges":%s}
                """.formatted(nodesJson, edgesJson));
    }

    @BeforeEach
    void setUp() {
        runtimeMapper = mock(WorkflowRuntimeMapper.class);
        nodeMapper = mock(WorkflowRuntimeNodeMapper.class);
        // 模拟数据库自增主键回填，使逐节点行的 runtimeId 断言成立
        when(runtimeMapper.insert(any(WorkflowRuntimeEntity.class))).thenAnswer(inv -> {
            inv.getArgument(0, WorkflowRuntimeEntity.class).setId(99L);
            return 1;
        });
        events = new ArrayList<>();
        engine = new WorkflowEngine(
                List.of(new com.gewu.module.workflow.node.StartNodeHandler(),
                        FAKE_LLM, FAKE_RETRIEVAL,
                        new com.gewu.module.workflow.node.EndNodeHandler()),
                runtimeMapper, nodeMapper);
    }

    private WorkflowEngine.EventListener capture() {
        return events::add;
    }

    @Test
    void 线性遍历_上下文逐节点传值_终态success() {
        WorkflowGraph g = graph(
                """
                [{"id":"s","type":"start"},
                 {"id":"answer","type":"llm","outputKey":"answer","config":{"prompt":"问题：{{query}}"}},
                 {"id":"retrieve","type":"knowledgeRetrieval","config":{"query":"{{answer}}"}},
                 {"id":"e","type":"end"}]
                """,
                """
                [{"source":"s","target":"answer"},{"source":"answer","target":"retrieve"},
                 {"source":"retrieve","target":"e"}]
                """);

        WorkflowRuntimeEntity runtime = engine.run(g, Map.of("query", "格物"), capture());

        assertThat(runtime.getStatus()).isEqualTo("success");
        // 传值链：input.query → llm 输出（outputKey=answer）→ done 事件终态内容
        assertThat(events.stream().map(AgentStreamResponse::getContent))
                .anyMatch(c -> c != null && c.contains("LLM<问题：格物>"));
        // 最终输出 = end 前最后一个产出节点（检索节点）的输出
        assertThat(runtime.getOutputJson()).contains("片段A内容");

        // 事件序列：action(节点开始)/tool_result(节点输出)/rag(检索命中)/done(终态)
        List<String> types = events.stream().map(AgentStreamResponse::getEventType).toList();
        assertThat(types).containsExactly(
                "action", "tool_result",                    // s（start 节点也有 action/tool_result）
                "action", "tool_result",                    // answer（outputKey 写入 answer）
                "action", "tool_result", "rag",             // retrieve（hitCount=2）
                "action", "done");                          // e + 终态
        AgentStreamResponse done = events.get(events.size() - 1);
        assertThat(done.getEventType()).isEqualTo("done");
        assertThat(done.getContent()).contains("片段A内容");
    }

    @Test
    void 条件分支_按上下文值路由到唯一分支() {
        WorkflowGraph g = graph(
                """
                [{"id":"s","type":"start"},
                 {"id":"ragPath","type":"llm","outputKey":"answer","config":{"prompt":"带资料：{{query}}"}},
                 {"id":"directPath","type":"llm","outputKey":"answer","config":{"prompt":"直答：{{query}}"}},
                 {"id":"e","type":"end"}]
                """,
                """
                [{"source":"s","target":"ragPath","condition":"{{mode}} == 'kb'"},
                 {"source":"s","target":"directPath","condition":"{{mode}} == 'free'"},
                 {"source":"ragPath","target":"e"},{"source":"directPath","target":"e"}]
                """);

        WorkflowRuntimeEntity hitKb = engine.run(g, Map.of("mode", "kb"), null);
        assertThat(hitKb.getStatus()).isEqualTo("success");
        assertThat(hitKb.getOutputJson()).contains("带资料：");

        WorkflowRuntimeEntity hitFree = engine.run(g, Map.of("mode", "free"), null);
        assertThat(hitFree.getStatus()).isEqualTo("success");
        assertThat(hitFree.getOutputJson()).contains("直答：").doesNotContain("带资料：");
    }

    @Test
    void 条件全不满足_判定失败并留档() {
        WorkflowGraph g = graph(
                """
                [{"id":"s","type":"start"},{"id":"a","type":"llm"},{"id":"e","type":"end"}]
                """,
                """
                [{"source":"s","target":"a","condition":"{{mode}} == 'x'"},
                 {"source":"a","target":"e"}]
                """);

        WorkflowRuntimeEntity runtime = engine.run(g, Map.of("mode", "other"), capture());

        assertThat(runtime.getStatus()).isEqualTo("failed");
        assertThat(runtime.getErrorMsg()).contains("没有可用出边");
        assertThat(events.stream().map(AgentStreamResponse::getEventType))
                .contains("error");
    }

    @Test
    void 未知节点类型_判定失败且失败节点留档() {
        WorkflowGraph g = graph(
                """
                [{"id":"s","type":"start"},{"id":"bad","type":"nope"},{"id":"e","type":"end"}]
                """,
                """
                [{"source":"s","target":"bad"},{"source":"bad","target":"e"}]
                """);

        WorkflowRuntimeEntity runtime = engine.run(g, Map.of(), null);

        assertThat(runtime.getStatus()).isEqualTo("failed");
        assertThat(runtime.getErrorMsg()).contains("未注册的节点类型");
    }

    @Test
    void 双表留档_runtime一行加逐节点行_含状态与耗时() {
        WorkflowGraph g = graph(
                """
                [{"id":"s","type":"start"},
                 {"id":"answer","type":"llm","outputKey":"answer","config":{"prompt":"{{query}}"}},
                 {"id":"e","type":"end"}]
                """,
                """
                [{"source":"s","target":"answer"},{"source":"answer","target":"e"}]
                """);

        // workflow_runtime：insert（running 快照）+ updateById（success 终态）
        List<String> insertStatuses = new ArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> {
            WorkflowRuntimeEntity e = inv.getArgument(0, WorkflowRuntimeEntity.class);
            e.setId(99L);
            insertStatuses.add(e.getStatus());
            return 1;
        }).when(runtimeMapper).insert(any(WorkflowRuntimeEntity.class));

        engine.run(g, Map.of("query", "你好"), null);

        ArgumentCaptor<WorkflowRuntimeEntity> rtCap =
                ArgumentCaptor.forClass(WorkflowRuntimeEntity.class);
        verify(runtimeMapper).insert(rtCap.capture());
        verify(runtimeMapper).updateById(rtCap.capture());
        // insert 时快照为 running；同一实体随后被回写为 success 终态
        assertThat(insertStatuses).containsExactly("running");
        assertThat(rtCap.getAllValues().get(1).getStatus()).isEqualTo("success");
        assertThat(rtCap.getAllValues().get(1).getOutputJson()).isNotBlank();
        assertThat(rtCap.getAllValues().get(1).getDurationMs()).isGreaterThanOrEqualTo(0);

        // workflow_runtime_node：s/answer/e 各一行，runtimeId 回填，状态 success
        ArgumentCaptor<WorkflowRuntimeNodeEntity> nodeCap =
                ArgumentCaptor.forClass(WorkflowRuntimeNodeEntity.class);
        verify(nodeMapper, times(3)).insert(nodeCap.capture());
        List<WorkflowRuntimeNodeEntity> rows = nodeCap.getAllValues();
        assertThat(rows).extracting(WorkflowRuntimeNodeEntity::getNodeId)
                .containsExactly("s", "answer", "e");
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.getStatus()).isEqualTo("success");
            assertThat(r.getRuntimeId()).isEqualTo(99L);
            assertThat(r.getDurationMs()).isGreaterThanOrEqualTo(0);
        });
        // 节点输出留档：llm 节点行含渲染后输出
        assertThat(rows.get(1).getOutputJson()).contains("LLM<你好>");
    }

    @Test
    void 四参run_留档runId且三参调用兼容为null() {
        WorkflowGraph g = graph(
                """
                [{"id":"s","type":"start"},
                 {"id":"a","type":"llm"},
                 {"id":"e","type":"end"}]
                """,
                """
                [{"source":"s","target":"a"},{"source":"a","target":"e"}]
                """);
        String runId = "trace-run-1";

        WorkflowRuntimeEntity withRunId = engine.run(g, Map.of(), null, runId);
        WorkflowRuntimeEntity legacy = engine.run(g, Map.of(), null);

        assertThat(withRunId.getRunId()).isEqualTo(runId);
        assertThat(legacy.getRunId()).isNull();
        // 留档写入时即携带 runId（非仅返回对象回填）
        ArgumentCaptor<WorkflowRuntimeEntity> cap = ArgumentCaptor.forClass(WorkflowRuntimeEntity.class);
        verify(runtimeMapper, times(2)).insert(cap.capture());
        assertThat(cap.getAllValues().get(0).getRunId()).isEqualTo(runId);
        assertThat(cap.getAllValues().get(1).getRunId()).isNull();
    }

    @Test
    void 双表留档_失败路径也逐节点留档() {
        WorkflowGraph g = graph(
                """
                [{"id":"s","type":"start"},{"id":"bad","type":"nope"},{"id":"e","type":"end"}]
                """,
                """
                [{"source":"s","target":"bad"},{"source":"bad","target":"e"}]
                """);

        engine.run(g, Map.of(), null);

        ArgumentCaptor<WorkflowRuntimeNodeEntity> nodeCap =
                ArgumentCaptor.forClass(WorkflowRuntimeNodeEntity.class);
        verify(nodeMapper, times(2)).insert(nodeCap.capture());
        assertThat(nodeCap.getAllValues().get(0).getNodeId()).isEqualTo("s");
        assertThat(nodeCap.getAllValues().get(0).getStatus()).isEqualTo("success");
        assertThat(nodeCap.getAllValues().get(1).getNodeId()).isEqualTo("bad");
        assertThat(nodeCap.getAllValues().get(1).getStatus()).isEqualTo("failed");
        assertThat(nodeCap.getAllValues().get(1).getErrorMsg()).contains("未注册的节点类型");
    }
}
