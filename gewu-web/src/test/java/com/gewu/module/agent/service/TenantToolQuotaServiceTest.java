package com.gewu.module.agent.service;

import com.gewu.module.agent.entity.TenantToolQuota;
import com.gewu.module.agent.mapper.TenantToolQuotaMapper;
import com.gewu.module.agent.tools.ToolRisk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V3.0.0 R5/T5.4：租户级工具配额单测（纯逻辑，无 Spring）。
 */
class TenantToolQuotaServiceTest {

    private TenantToolQuotaMapper mapper;
    private TenantToolQuotaService service;

    /** 表行：tenant=9，EXTERNAL 限 1 并发/1 每分钟/10 日额 */
    private TenantToolQuota row(long tenantId, String risk, int conc, int pm, int daily, int enabled) {
        TenantToolQuota q = new TenantToolQuota();
        q.setTenantId(tenantId);
        q.setRiskLevel(risk);
        q.setMaxConcurrent(conc);
        q.setMaxPerMinute(pm);
        q.setMaxDaily(daily);
        q.setEnabled(enabled);
        return q;
    }

    @BeforeEach
    void setUp() {
        mapper = mock(TenantToolQuotaMapper.class);
        service = new TenantToolQuotaService(mapper);
    }

    @Test
    void noRowFallsBackToDefaults() {
        when(mapper.selectList(any())).thenReturn(List.of());
        var lim = service.resolveLimits(1L, ToolRisk.EXTERNAL);
        assertEquals(TenantToolQuotaService.DEFAULT_EXTERNAL, lim);
        assertEquals(TenantToolQuotaService.DEFAULT_DANGEROUS, service.resolveLimits(1L, ToolRisk.DANGEROUS));
    }

    @Test
    void safeAndDynamicAreNotGated() {
        assertFalse(service.isGated(ToolRisk.SAFE));
        assertFalse(service.isGated(ToolRisk.DYNAMIC));
        assertTrue(service.isGated(ToolRisk.EXTERNAL));
        assertTrue(service.isGated(ToolRisk.DANGEROUS));
    }

    @Test
    void perMinuteOverLimitDeniedWithRetryAfter() {
        when(mapper.selectList(any())).thenReturn(List.of(row(9L, "EXTERNAL", 5, 1, 100, 1)));
        var d1 = service.tryAcquire(9L, ToolRisk.EXTERNAL);
        assertTrue(d1.allowed());
        var d2 = service.tryAcquire(9L, ToolRisk.EXTERNAL);
        assertFalse(d2.allowed());
        assertTrue(d2.retryAfterSeconds() > 0);
        assertTrue(d2.reason().contains("每分钟"));
        service.release(9L, ToolRisk.EXTERNAL);
    }

    @Test
    void concurrencyReleaseRestoresCapacity() {
        when(mapper.selectList(any())).thenReturn(List.of(row(9L, "DANGEROUS", 1, 10, 100, 1)));
        assertTrue(service.tryAcquire(9L, ToolRisk.DANGEROUS).allowed());
        var denied = service.tryAcquire(9L, ToolRisk.DANGEROUS);
        assertFalse(denied.allowed());
        assertTrue(denied.reason().contains("并发"));
        service.release(9L, ToolRisk.DANGEROUS);
        assertTrue(service.tryAcquire(9L, ToolRisk.DANGEROUS).allowed());
        service.release(9L, ToolRisk.DANGEROUS);
    }

    @Test
    void tenantsAreIsolated() {
        when(mapper.selectList(any())).thenReturn(List.of(row(9L, "EXTERNAL", 5, 1, 100, 1)));
        assertTrue(service.tryAcquire(9L, ToolRisk.EXTERNAL).allowed());
        // 其他租户不受 tenant=9 配额影响（走默认 30/min）
        assertTrue(service.tryAcquire(1L, ToolRisk.EXTERNAL).allowed());
        service.release(9L, ToolRisk.EXTERNAL);
    }

    @Test
    void enabledZeroRowMeansUnlimited() {
        when(mapper.selectList(any())).thenReturn(List.of(row(9L, "EXTERNAL", 1, 1, 1, 0)));
        assertTrue(service.isUnlimited(9L, ToolRisk.EXTERNAL));
        assertFalse(service.isUnlimited(1L, ToolRisk.EXTERNAL));
    }

    @Test
    void dailyLimitDenied() {
        when(mapper.selectList(any())).thenReturn(List.of(row(9L, "EXTERNAL", 5, 100, 1, 1)));
        assertTrue(service.tryAcquire(9L, ToolRisk.EXTERNAL).allowed());
        var d = service.tryAcquire(9L, ToolRisk.EXTERNAL);
        assertFalse(d.allowed());
        assertTrue(d.reason().contains("今日额度"));
        service.release(9L, ToolRisk.EXTERNAL);
    }

    @Test
    void upsertRejectsNonGatedRiskLevel() {
        TenantToolQuota bad = row(1L, "SAFE", 1, 1, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> service.upsert(bad));
    }
}
