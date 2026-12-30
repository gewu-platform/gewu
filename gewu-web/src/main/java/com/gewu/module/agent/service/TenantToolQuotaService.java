package com.gewu.module.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.module.agent.entity.TenantToolQuota;
import com.gewu.module.agent.mapper.TenantToolQuotaMapper;
import com.gewu.module.agent.tools.ToolRisk;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 租户级工具/沙箱配额（V3.0.0 R5/T5.4.1）——进程内实现（T5.4 取舍：多实例下退化为
 * 单实例语义，对齐 RateLimitFilter 既有声明；分布式限流待 R6 后升级）。
 *
 * <p>仅限 {@code EXTERNAL}/{@code DANGEROUS} 两级（计划红线：SAFE/DYNAMIC 不限）。
 * 配额来源：tenant_tool_quota 表行（enabled=1）→ 无行用内置默认。
 * 超限语义（T5.4.3）：工具执行漏斗返回模型可见拒绝串（含 Retry-After 秒数），与限流分层可区分；
 * 审计 {@code agent.tenant_quota_denied}。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantToolQuotaService {

    private final TenantToolQuotaMapper quotaMapper;

    /** 内置默认（无表行时）：宽松兜底，只防拖垮不卡正常使用 */
    public static final Limits DEFAULT_EXTERNAL = new Limits(8, 30, 1000);
    public static final Limits DEFAULT_DANGEROUS = new Limits(4, 10, 200);

    /** 配额规则（不可变，快照传参） */
    public record Limits(int maxConcurrent, int maxPerMinute, int maxDaily) {}

    /** 超限判定结果：allowed=false 时 retryAfterSeconds 供模型/调用方等待提示 */
    public record Decision(boolean allowed, String reason, int retryAfterSeconds) {}

    /** 单实例实时计数：并发 + 固定分钟窗 + 日额（按日期滚动） */
    private static final class State {
        final AtomicInteger concurrent = new AtomicInteger();
        long minuteStart;
        int minuteCount;
        LocalDate day;
        int dayCount;
    }

    private final Map<String, State> live = new ConcurrentHashMap<>();
    private final Object configLock = new Object();
    private volatile Map<String, Limits> configCache = Map.of();
    private volatile java.util.Set<String> unlimitedKeys = java.util.Set.of();
    private volatile long configLoadedAt = 0;

    /** enabled=0 行：该租户该级旁路不限（T5.4.1 语义） */
    public boolean isUnlimited(long tenantId, ToolRisk risk) {
        refreshIfNeeded();
        return unlimitedKeys.contains(tenantId + ":" + risk.name());
    }

    /** 该风险级是否纳入配额（SAFE/DYNAMIC 不限） */
    public boolean isGated(ToolRisk risk) {
        return risk == ToolRisk.EXTERNAL || risk == ToolRisk.DANGEROUS;
    }

    /** 尝试占额：通过则并发已 +1，必须配对 {@link #release} */
    public Decision tryAcquire(long tenantId, ToolRisk risk) {
        Limits limits = resolveLimits(tenantId, risk);
        State st = live.computeIfAbsent(key(tenantId, risk), k -> new State());
        synchronized (st) {
            long now = System.currentTimeMillis();
            if (now - st.minuteStart >= 60_000L) {
                st.minuteStart = now;
                st.minuteCount = 0;
            }
            LocalDate today = LocalDate.now();
            if (!today.equals(st.day)) {
                st.day = today;
                st.dayCount = 0;
            }
            if (st.concurrent.get() >= limits.maxConcurrent()) {
                return new Decision(false, "并发已达上限 " + limits.maxConcurrent(), 5);
            }
            if (st.minuteCount >= limits.maxPerMinute()) {
                int wait = (int) Math.max(1, (60_000L - (now - st.minuteStart)) / 1000L);
                return new Decision(false, "每分钟频次已达上限 " + limits.maxPerMinute(), wait);
            }
            if (st.dayCount >= limits.maxDaily()) {
                return new Decision(false, "今日额度已用尽 " + limits.maxDaily(), 60);
            }
            st.minuteCount++;
            st.dayCount++;
            st.concurrent.incrementAndGet();
            return new Decision(true, null, 0);
        }
    }

    /** 释放并发占用（与 tryAcquire 配对；频次/日额不回收——已消耗） */
    public void release(long tenantId, ToolRisk risk) {
        State st = live.get(key(tenantId, risk));
        if (st != null) {
            st.concurrent.decrementAndGet();
        }
    }

    /** 规则解析：表行（enabled=1）优先，无行/旁路用默认；30s 缓存 */
    public Limits resolveLimits(long tenantId, ToolRisk risk) {
        refreshIfNeeded();
        Limits cached = configCache.get(tenantId + ":" + risk.name());
        if (cached != null) {
            return cached;
        }
        return risk == ToolRisk.EXTERNAL ? DEFAULT_EXTERNAL : DEFAULT_DANGEROUS;
    }

    /** 管理端：某租户全部配额行 */
    public List<TenantToolQuota> listByTenant(long tenantId) {
        return quotaMapper.selectList(new LambdaQueryWrapper<TenantToolQuota>()
                .eq(TenantToolQuota::getTenantId, tenantId)
                .orderByAsc(TenantToolQuota::getRiskLevel));
    }

    /** 管理端：upsert 覆盖（riskLevel 仅接受 EXTERNAL/DANGEROUS）并即时失效缓存 */
    public TenantToolQuota upsert(TenantToolQuota row) {
        String risk = row.getRiskLevel();
        if (!"EXTERNAL".equals(risk) && !"DANGEROUS".equals(risk)) {
            throw new IllegalArgumentException("riskLevel 仅支持 EXTERNAL / DANGEROUS");
        }
        TenantToolQuota existing = quotaMapper.selectOne(new LambdaQueryWrapper<TenantToolQuota>()
                .eq(TenantToolQuota::getTenantId, row.getTenantId())
                .eq(TenantToolQuota::getRiskLevel, risk));
        row.setUpdateTime(java.time.LocalDateTime.now());
        if (existing != null) {
            row.setId(existing.getId());
            quotaMapper.updateById(row);
        } else {
            quotaMapper.insert(row);
        }
        evictConfig();
        return row;
    }

    private void refreshIfNeeded() {
        if (System.currentTimeMillis() - configLoadedAt < 30_000L) {
            return;
        }
        synchronized (configLock) {
            if (System.currentTimeMillis() - configLoadedAt < 30_000L) {
                return;
            }
            Map<String, Limits> m = new ConcurrentHashMap<>();
            java.util.Set<String> un = new java.util.HashSet<>();
            try {
                for (TenantToolQuota q : quotaMapper.selectList(null)) {
                    if (q.getEnabled() != null && q.getEnabled() == 0) {
                        un.add(q.getTenantId() + ":" + q.getRiskLevel());
                        continue;
                    }
                    m.put(q.getTenantId() + ":" + q.getRiskLevel(),
                            new Limits(q.getMaxConcurrent(), q.getMaxPerMinute(), q.getMaxDaily()));
                }
            } catch (Exception e) {
                log.warn("[TenantQuota] 配额表读取失败，沿用默认/旧缓存：{}", e.getMessage());
            }
            configCache = m;
            unlimitedKeys = un;
            configLoadedAt = System.currentTimeMillis();
        }
    }

    private void evictConfig() {
        synchronized (configLock) {
            configCache = Map.of();
            configLoadedAt = 0;
        }
    }

    private static String key(long tenantId, ToolRisk risk) {
        return tenantId + ":" + risk.name();
    }
}
