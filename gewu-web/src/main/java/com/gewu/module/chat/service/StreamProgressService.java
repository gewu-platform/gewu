package com.gewu.module.chat.service;

import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * V2.13.1：流式生成进度登记（内存态，进程内）。
 * <p>
 * 流式内容完成才落库（assistant 消息），生成期间刷新页面用户侧只见 user 消息 + 误导性 typing 点。
 * 本服务在流开始/结束时登记/注销，前端刷新后可查询「该会话是否有在途生成」，显示"正在生成"占位并轮询补全。
 * <p>
 * 兜底：条目带时间戳，查询时超过 10 分钟视为僵尸（进程重启/流异常未注销）自动忽略。
 */
@Service
public class StreamProgressService {

    /** 兜底过期：超过该时长的在途登记视为僵尸条目（毫秒） */
    private static final long STALE_MS = 10 * 60 * 1000L;

    private final Map<String, Long> inFlight = new ConcurrentHashMap<>();

    /** 流开始：登记会话 */
    public void start(String sessionId) {
        if (sessionId != null && !sessionId.isBlank()) {
            inFlight.put(sessionId, System.currentTimeMillis());
        }
    }

    /** 流结束（完成或失败）：注销会话 */
    public void finish(String sessionId) {
        if (sessionId != null) {
            inFlight.remove(sessionId);
            finishWaiters(sessionId);
        }
    }

    /** 该会话是否有在途生成（含僵尸条目过滤） */
    public boolean isInFlight(String sessionId) {
        Long startedAt = inFlight.get(sessionId);
        if (startedAt == null) {
            return false;
        }
        if (System.currentTimeMillis() - startedAt > STALE_MS) {
            inFlight.remove(sessionId);
            return false;
        }
        return true;
    }

    /** 在途开始的毫秒时间戳（无在途返回 null） */
    public Long startedAt(String sessionId) {
        Long startedAt = inFlight.get(sessionId);
        if (startedAt == null) {
            return null;
        }
        if (System.currentTimeMillis() - startedAt > STALE_MS) {
            inFlight.remove(sessionId);
            return null;
        }
        return startedAt;
    }

    /** 完成通知等待者（前端轮询提前唤醒；当前轮询版未用，预留） */
    private void finishWaiters(String sessionId) {
        // 预留：后续可改 SSE 推送通知
    }
}
