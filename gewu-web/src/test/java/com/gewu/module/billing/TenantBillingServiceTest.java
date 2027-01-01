package com.gewu.module.billing;

import com.gewu.common.BizException;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.billing.entity.TenantBalance;
import com.gewu.module.billing.mapper.BillingRecordMapper;
import com.gewu.module.billing.mapper.TenantBalanceMapper;
import com.gewu.module.billing.service.TenantBillingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V3.0.0 R1 T1.2/T1.3 核心语义单测：预检拒绝 / 后扣幂等 / 充值校验。
 */
class TenantBillingServiceTest {

    private TenantBalanceMapper balanceMapper;
    private BillingRecordMapper recordMapper;
    private TenantBillingService service;
    // V3.0.1 B4.4：新增兑底价判定依赖（LlmModelMapper）——默认 mock 返回 null = 未配置定价

    private TenantBalance balanceRow;

    @BeforeEach
    void setUp() {
        balanceMapper = mock(TenantBalanceMapper.class);
        recordMapper = mock(BillingRecordMapper.class);
        service = new TenantBillingService(balanceMapper, recordMapper, mock(AuditService.class),
                mock(com.gewu.module.setting.mapper.LlmModelMapper.class));
        balanceRow = new TenantBalance();
        balanceRow.setTenantId(1L);
        balanceRow.setBalance(new BigDecimal("5.00"));
        balanceRow.setTotalCharged(new BigDecimal("5.00"));
        balanceRow.setTotalSpent(BigDecimal.ZERO);
        when(balanceMapper.selectOne(any())).thenReturn(balanceRow);
    }

    @Test
    @DisplayName("预检：余额 <=0 抛 BizException 提示充值")
    void precheckRejectsWhenZeroOrNegative() {
        balanceRow.setBalance(BigDecimal.ZERO);
        assertThatThrownBy(() -> service.precheck(1L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("余额不足");
        balanceRow.setBalance(new BigDecimal("-1"));
        assertThatThrownBy(() -> service.precheck(1L)).isInstanceOf(BizException.class);
        balanceRow.setBalance(new BigDecimal("0.01"));
        service.precheck(1L); // 不抛
    }

    @Test
    @DisplayName("充值：金额必须为正数")
    void rechargeRequiresPositiveAmount() {
        assertThatThrownBy(() -> service.recharge(1L, BigDecimal.ZERO, null))
                .isInstanceOf(BizException.class).hasMessageContaining("正数");
        assertThatThrownBy(() -> service.recharge(1L, new BigDecimal("-1"), null))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("后扣：cost<=0 返回 ZERO 不写流水")
    void chargeIgnoresZeroCost() {
        BigDecimal r = service.chargeUsage(1L, 100L, "run-1", "m", 10, 5, BigDecimal.ZERO, null);
        assertThat(r).isEqualByComparingTo(BigDecimal.ZERO);
        Mockito.verify(recordMapper, Mockito.never()).insert(any(com.gewu.module.billing.entity.BillingRecord.class));
    }

    @Test
    @DisplayName("后扣：DuplicateKey 幂等跳过返回 ZERO")
    void chargeIdempotentOnDuplicateKey() {
        when(recordMapper.insert(any(com.gewu.module.billing.entity.BillingRecord.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("usage_id unique"));
        BigDecimal r = service.chargeUsage(1L, 100L, "run-1", "m", 10, 5,
                new BigDecimal("0.01"), null);
        assertThat(r).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("后扣：余额不足（条件 UPDATE 0 行）→ 不扣余额，流水留档")
    void chargeSkipsOnInsufficientBalance() {
        when(balanceMapper.update(any(), any())).thenReturn(0); // 条件 UPDATE 未命中
        BigDecimal r = service.chargeUsage(1L, 100L, "run-1", "m", 10, 5,
                new BigDecimal("0.01"), null);
        assertThat(r).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(balanceRow.getBalance()).isEqualByComparingTo(new BigDecimal("5.00"));
    }
}
