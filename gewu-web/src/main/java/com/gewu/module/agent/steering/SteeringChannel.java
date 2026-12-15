package com.gewu.module.agent.steering;

import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * V2.17.x/M-7：steering 注入通道（feat-03 中期项，OpenClaw 会话中注入对标）。
 *
 * <p>语义：会话有进行中的 run 时，新消息不另起第二个 run——persist 后注入通道，
 * 进行中的 Agent 循环在<b>迭代间隙</b> drain 并作为 UserMessage 加入上下文，
 * 模型「边干边听」新指令；通道随 run 结束清空。</p>
 *
 * <p>注意：普通 chat（单次 LLM 调用）物理上无法中途注入——chat 路径的新消息
 * 落库后天然进入下一轮交换的历史（DB 历史），属于队列语义，不经本通道。
 * 本通道只服务 Agent 多迭代循环。</p>
 */
@Component
public class SteeringChannel {

    /**
     * 注入消息。
     */
    public record SteeredMessage(String content, Long userId, LocalDateTime at) {
    }

    private final Map<String, Queue<SteeredMessage>> queues = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    /** 会话是否有进行中的 run（决定新消息走 steering 还是正常新 run） */
    public boolean hasInFlight(String sessionId) {
        return sessionId != null && inFlight.contains(sessionId);
    }

    /** run 开始：开启该会话的 steering 通道 */
    public void markInFlight(String sessionId) {
        if (sessionId != null) {
            inFlight.add(sessionId);
        }
    }

    /**
     * run 结束：关闭通道并清空队列。
     * 队列残留的 steered 消息在 steer 时已落库（历史来自 DB），下一轮自然生效。
     */
    public void markDone(String sessionId) {
        if (sessionId != null) {
            inFlight.remove(sessionId);
            queues.remove(sessionId);
        }
    }

    /**
     * 注入消息到进行中 run 的通道。
     *
     * @return true=已入队（会话确有进行中 run）；false=无进行中 run（调用方走正常新 run 路径）
     */
    public boolean steer(String sessionId, String content, Long userId) {
        if (sessionId == null || !hasInFlight(sessionId)) {
            return false;
        }
        queues.computeIfAbsent(sessionId, k -> new ConcurrentLinkedQueue<>())
                .add(new SteeredMessage(content, userId, LocalDateTime.now()));
        return true;
    }

    /** 迭代间隙 drain：取走全部注入消息（模型循环加入上下文） */
    public List<SteeredMessage> drain(String sessionId) {
        if (sessionId == null) {
            return List.of();
        }
        Queue<SteeredMessage> q = queues.get(sessionId);
        if (q == null) {
            return List.of();
        }
        List<SteeredMessage> out = new ArrayList<>();
        SteeredMessage m;
        while ((m = q.poll()) != null) {
            out.add(m);
        }
        return out;
    }
}
