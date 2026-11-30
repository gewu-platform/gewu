package com.gewu.module.agent.dto;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.10.0 R1：子 Agent 生命周期事件 SSE 契约测试。
 *
 * <p>覆盖：subagent_* 事件载荷字段（runId/workerAgentId/childSessionId/startedAt/durationMs）、
 * 终态与非终态差异、既有事件类型向后兼容（新增字段不污染旧载荷）。</p>
 */
class AgentStreamResponseSubagentLifecycleTest {

    @Test
    void 生命周期事件载荷字段完整_非终态不带duration() {
        AgentStreamResponse started = AgentStreamResponse.subAgentLifecycle(
                "subagent_started", "run-1", "worker-a", "child-1", "任务描述摘要",
                1_700_000_000_000L, null);
        AgentStreamResponse running = AgentStreamResponse.subAgentLifecycle(
                "subagent_running", "run-1", "worker-a", "child-1", null,
                1_700_000_000_000L, null);
        AgentStreamResponse completed = AgentStreamResponse.subAgentLifecycle(
                "subagent_completed", "run-1", "worker-a", "child-1", null,
                1_700_000_000_000L, 42_000L);
        AgentStreamResponse failed = AgentStreamResponse.subAgentLifecycle(
                "subagent_failed", "run-1", "worker-a", "child-1", "模型调用超时",
                1_700_000_000_000L, 12_000L);

        assertThat(started.getEventType()).isEqualTo("subagent_started");
        assertThat(started.getRunId()).isEqualTo("run-1");
        assertThat(started.getWorkerAgentId()).isEqualTo("worker-a");
        assertThat(started.getChildSessionId()).isEqualTo("child-1");
        assertThat(started.getStartedAt()).isEqualTo(1_700_000_000_000L);
        assertThat(started.getDurationMs()).isNull();

        assertThat(running.getRunId()).isEqualTo("run-1");
        assertThat(running.getDurationMs()).isNull();

        assertThat(completed.getDurationMs()).isEqualTo(42_000L);
        assertThat(completed.getContent()).isNull();

        assertThat(failed.getDurationMs()).isEqualTo(12_000L);
        assertThat(failed.getContent()).isEqualTo("模型调用超时");
    }

    @Test
    void 既有事件类型向后兼容_新增字段保持null() {
        AgentStreamResponse iteration = AgentStreamResponse.iteration(1);
        AgentStreamResponse thought = AgentStreamResponse.thought("思考", 1);
        AgentStreamResponse action = AgentStreamResponse.action("agent_dispatch", "{}", 1);
        AgentStreamResponse done = AgentStreamResponse.done("答案", 2, List.of("t"), "model-x");
        AgentStreamResponse rag = AgentStreamResponse.rag(3);

        for (AgentStreamResponse event : List.of(iteration, thought, action, done, rag)) {
            assertThat(event.getRunId()).isNull();
            assertThat(event.getWorkerAgentId()).isNull();
            assertThat(event.getChildSessionId()).isNull();
            assertThat(event.getStartedAt()).isNull();
            assertThat(event.getDurationMs()).isNull();
        }

        // 既有语义不变
        assertThat(iteration.getEventType()).isEqualTo("iteration");
        assertThat(thought.getContent()).isEqualTo("思考");
        assertThat(action.getToolName()).isEqualTo("agent_dispatch");
        assertThat(done.getContent()).isEqualTo("答案");
        assertThat(rag.getRagHits()).isEqualTo(3);
    }
}
