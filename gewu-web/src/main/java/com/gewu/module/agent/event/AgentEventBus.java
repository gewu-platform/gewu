package com.gewu.module.agent.event;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Agent 事件总线（V3.0.0 R10/TR1）——进程内发布/订阅（R6 取舍：多实例下事件仅本实例可见，
 * 与限流/配额同语义声明；分布式事件总线列候选）。
 *
 * <p>事件类型：agent.turn_completed / subagent.done / workflow.completed / inbox.message。
 * 订阅方为 BotExecutionService（event 型触发器派发 Bot 回合）。发布失败仅告警不阻断主链路。</p>
 */
@Slf4j
@Component
public class AgentEventBus {

    /** 事件负载：type + 载荷（agentId/sessionId/runId/content） */
    public record AgentEvent(String type, String agentId, String sessionId, String runId, String content) {}

    @FunctionalInterface
    public interface Listener {
        void onEvent(AgentEvent event);
    }

    private final Map<String, List<Listener>> listeners = new ConcurrentHashMap<>();

    public void subscribe(String eventType, Listener listener) {
        listeners.computeIfAbsent(eventType, k -> new CopyOnWriteArrayList<>()).add(listener);
    }

    /** 发布事件：同步派发给订阅方（异常隔离，不阻断发布方主链路） */
    public void publish(AgentEvent event) {
        List<Listener> ls = listeners.get(event.type());
        if (ls == null || ls.isEmpty()) {
            return;
        }
        for (Listener l : ls) {
            try {
                l.onEvent(event);
            } catch (Exception e) {
                log.warn("[EventBus] 订阅方处理异常（隔离）：type={}, err={}", event.type(), e.getMessage());
            }
        }
    }
}
