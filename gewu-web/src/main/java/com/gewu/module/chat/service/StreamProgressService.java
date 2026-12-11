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

    /** clientMsgId 幂等登记：id -> 登记时间戳（V2.13.2 配套：窗口内同 ID 重复请求拒收） */
    private final Map<String, Long> recentClientMsgIds = new ConcurrentHashMap<>();

    /** 幂等去重窗口：登记保留时长（在途 + 完成后短窗内同 ID 均拒收，防响应结束后重放） */
    private static final long DEDUP_TTL_MS = 2 * 60 * 1000L;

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

    // ==================== clientMsgId 幂等去重（V2.13.2 配套） ====================

    /**
     * 尝试登记 clientMsgId（幂等闸门）。
     *
     * <p>背景：实测父会话出现 4 条相同 user 消息且 request_id 各异——非前端重试逻辑
     * （前端链路无重发代码），为外部来源的真实重复 HTTP 请求（浏览器扩展/代理层重放）。
     * 服务端按 clientMsgId 权威去重是唯一可靠防线。</p>
     *
     * <p>语义：同 ID 在首次登记后的 {@link #DEDUP_TTL_MS} 窗口内再次登记一律拒绝
     * （无论在途还是已完成）——防在途双写 user + 防响应结束后短窗重放；
     * 窗口过期自动清除。未携带 ID 的旧客户端直接放行（向后兼容）。</p>
     *
     * @return true=首次登记放行；false=窗口内重复，拒收
     */
    public boolean tryRegisterClientMsgId(String clientMsgId) {
        if (clientMsgId == null || clientMsgId.isBlank()) {
            return true;
        }
        long now = System.currentTimeMillis();
        evictExpiredClientMsgIds(now);
        // putIfAbsent 原子性：并发同 ID 只有一个登记成功
        return recentClientMsgIds.putIfAbsent(clientMsgId, now) == null;
    }

    /** 过期条目清理：容量阈值以下不遍历（putIfAbsent 语义已正确），超过则均摊清除 */
    private void evictExpiredClientMsgIds(long now) {
        if (recentClientMsgIds.size() < 64) {
            return;
        }
        recentClientMsgIds.entrySet().removeIf(e -> now - e.getValue() > DEDUP_TTL_MS);
    }
}
