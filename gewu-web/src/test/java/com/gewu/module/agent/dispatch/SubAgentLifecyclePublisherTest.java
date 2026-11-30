package com.gewu.module.agent.dispatch;

import com.gewu.module.agent.dto.AgentStreamResponse;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * V2.10.0 R1：子 Agent 生命周期事件发布器测试（纯逻辑，无 Spring 上下文）。
 *
 * <p>覆盖：会话寻址投递、跨线程投递（批量派发线程池场景）、
 * 监听者异常隔离、注销后停止投递、无监听者静默空操作。</p>
 */
class SubAgentLifecyclePublisherTest {

    @Test
    void 按主会话ID投递_仅注册会话收到事件() {
        SubAgentLifecyclePublisher publisher = new SubAgentLifecyclePublisher();
        List<AgentStreamResponse> received = new ArrayList<>();
        AutoCloseable listener = publisher.register("session-a", received::add);
        try {
            publisher.publish("session-a", subAgentEvent("subagent_started"));
            publisher.publish("session-b", subAgentEvent("subagent_started"));
        } finally {
            closeQuietly(listener);
        }

        assertThat(received).hasSize(1);
        assertThat(received.get(0).getEventType()).isEqualTo("subagent_started");
        assertThat(received.get(0).getRunId()).isEqualTo("run-1");
        assertThat(received.get(0).getWorkerAgentId()).isEqualTo("worker-a");
    }

    @Test
    void 跨线程发布_批量派发线程池投递可达且有序保真() throws Exception {
        SubAgentLifecyclePublisher publisher = new SubAgentLifecyclePublisher();
        List<AgentStreamResponse> received = new ArrayList<>();
        // 每个 lifecycle 事件到齐才放行（原为 1）：首事件到达即断言会与第二条事件投递产生跨线程时序竞争
        CountDownLatch done = new CountDownLatch(2);
        AtomicReference<Exception> failure = new AtomicReference<>();
        AutoCloseable listener = publisher.register("session-x", event -> {
            synchronized (received) {
                received.add(event);
            }
            done.countDown();
        });
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(() -> {
                try {
                    // 模拟 agent_dispatch_batch 工作线程内的生命周期发布
                    publisher.publish("session-x", subAgentEvent("subagent_started"));
                    publisher.publish("session-x", subAgentEvent("subagent_completed"));
                } catch (Exception e) {
                    failure.set(e);
                }
            });
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
            listener.close();
        }

        assertThat(failure.get()).isNull();
        assertThat(received).extracting(AgentStreamResponse::getEventType)
                .containsExactly("subagent_started", "subagent_completed");
    }

    @Test
    void 单个监听者异常_不影响其他监听者与发布方() {
        SubAgentLifecyclePublisher publisher = new SubAgentLifecyclePublisher();
        List<AgentStreamResponse> received = new ArrayList<>();
        AutoCloseable bad = publisher.register("session-e", event -> {
            throw new IllegalStateException("模拟 SSE 断开");
        });
        AutoCloseable good = publisher.register("session-e", received::add);
        try {
            assertThatCode(() -> publisher.publish("session-e", subAgentEvent("subagent_running")))
                    .doesNotThrowAnyException();
        } finally {
            closeQuietly(bad);
            closeQuietly(good);
        }

        assertThat(received).hasSize(1);
        assertThat(received.get(0).getEventType()).isEqualTo("subagent_running");
    }

    @Test
    void 注销后不再投递_无监听者发布为静默空操作() {
        SubAgentLifecyclePublisher publisher = new SubAgentLifecyclePublisher();
        List<AgentStreamResponse> received = new ArrayList<>();
        AutoCloseable listener = publisher.register("session-u", received::add);
        publisher.publish("session-u", subAgentEvent("subagent_started"));
        closeQuietly(listener);
        // 注销后投递被丢弃；未注册会话直接空操作
        publisher.publish("session-u", subAgentEvent("subagent_completed"));
        assertThatCode(() -> publisher.publish("session-never-registered", subAgentEvent("subagent_failed")))
                .doesNotThrowAnyException();

        assertThat(received).hasSize(1);
        assertThat(received.get(0).getEventType()).isEqualTo("subagent_started");
    }

    private static AgentStreamResponse subAgentEvent(String eventType) {
        return AgentStreamResponse.subAgentLifecycle(eventType, "run-1", "worker-a",
                "child-1", "任务摘要", 1_700_000_000_000L, eventType.endsWith("ed") ? 1_234L : null);
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignore) {
            // 注销失败不影响断言
        }
    }
}
