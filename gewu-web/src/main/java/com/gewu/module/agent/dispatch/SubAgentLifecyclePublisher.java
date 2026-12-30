package com.gewu.module.agent.dispatch;

import com.gewu.module.agent.dto.AgentStreamResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * V2.10.0 R1：子 Agent 生命周期事件发布器。
 *
 * <p>职责：把 {@code SubAgentRunner.runSubAgent} 执行链路上的生命周期事件
 * （subagent_started / subagent_running / subagent_completed / subagent_failed）
 * 按主会话 ID 转发给注册中的监听者（当前唯一消费者是主会话 SSE 流）。</p>
 *
 * <p>线程模型依据：派发上下文 {@link DispatchContext} 携带 parentSessionId，
 * 事件发布以「会话 ID 为键」而非 ThreadLocal——单发派发在 SSE 执行线程上同步调用，
 * 批量派发（agent_dispatch_batch）在独立线程池上并发调用，二者都要求发布点
 * 可跨线程到达监听者，故监听表使用并发容器，发布时逐个调用并吞掉单点异常
 * （进度事件失败不得影响派发主链路）。</p>
 *
 * <p>无监听者时发布为静默空操作：同步对话（非流式）链路无 SSE 消费方，
 * 事件自然丢弃，行为向后兼容。</p>
 */
@Slf4j
@Component
public class SubAgentLifecyclePublisher {

    /** 主会话 ID → 该会话流上注册的监听者列表 */

    /** V3.0.0 R10/TR1：Agent 事件总线（进程内；发布失败不阻断主链路） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.gewu.module.agent.event.AgentEventBus agentEventBus;

    /** 发布领域事件（turn 完成/子代理完成等；订阅方为 Bot 事件触发桥） */
    public void publishAgentEvent(com.gewu.module.agent.event.AgentEventBus.AgentEvent event) {
        if (agentEventBus == null) {
            return;
        }
        try {
            agentEventBus.publish(event);
        } catch (Exception e) {
            log.warn("[EventBus] 发布异常（隔离）：{}", e.getMessage());
        }
    }
    private final Map<String, CopyOnWriteArrayList<Consumer<AgentStreamResponse>>> listenersBySession =
            new ConcurrentHashMap<>();

    /**
     * 为指定主会话注册生命周期事件监听者。
     *
     * @param parentSessionId 主会话 ID（子会话挂靠的父会话）
     * @param listener        事件消费者（通常为主会话流的 sink 写入器）
     * @return 句柄，调用 {@code close()} 注销监听（幂等）
     */
    public AutoCloseable register(String parentSessionId, Consumer<AgentStreamResponse> listener) {
        if (parentSessionId == null || parentSessionId.isBlank() || listener == null) {
            return () -> { };
        }
        CopyOnWriteArrayList<Consumer<AgentStreamResponse>> list =
                listenersBySession.computeIfAbsent(parentSessionId, k -> new CopyOnWriteArrayList<>());
        list.add(listener);
        return () -> {
            list.remove(listener);
            // 空表回收，避免长驻会话累积空桶
            if (list.isEmpty()) {
                listenersBySession.remove(parentSessionId, list);
            }
        };
    }

    /**
     * 向主会话的监听者发布一条生命周期事件。
     *
     * <p>任一监听者抛异常仅记录告警，不影响其他监听者与发布方。</p>
     */
    public void publish(String parentSessionId, AgentStreamResponse event) {
        if (parentSessionId == null || parentSessionId.isBlank() || event == null) {
            return;
        }
        List<Consumer<AgentStreamResponse>> list = listenersBySession.get(parentSessionId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (Consumer<AgentStreamResponse> listener : list) {
            try {
                listener.accept(event);
            } catch (Exception e) {
                log.warn("[SubAgentLifecycle] 事件投递失败（不影响派发主链路）：session={}, eventType={}, err={}",
                        parentSessionId, event.getEventType(), e.getMessage());
            }
        }
    }
}
