package com.gewu.module.monitor.service;

import com.gewu.common.BizException;
import com.gewu.infrastructure.redis.RedisCacheService;
import com.gewu.module.monitor.mapper.LlmCallLogMapper;
import com.gewu.module.user.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * V2.17.3/low-02：配额闸门安全回归（sec-06/mid-06 接入 prompt execute 与 workflow run 的闸门本体）。
 *
 * <p>覆盖：Redis 快路径拒绝（429）/ DB 回源拒绝（429）/ 未超限放行 / 配额开关关闭放行 /
 * 匿名（userId=null）放行（公开端点由认证层拦截，闸门不重复拦截）。</p>
 */
@ExtendWith(MockitoExtension.class)
class UsageQuotaServiceCheckQuotaTest {

    @Mock
    private RedisCacheService redisCacheService;

    @Mock
    private LlmCallLogMapper llmCallLogMapper;

    @Mock
    private UserMapper userMapper;

    private UsageQuotaService service;

    @BeforeEach
    void setUp() throws Exception {
        service = new UsageQuotaService(llmCallLogMapper, userMapper, redisCacheService);
        // enabled/dailyTokenLimit 为 @Value 字段：反射注入测试值
        var enabledField = UsageQuotaService.class.getDeclaredField("enabled");
        enabledField.setAccessible(true);
        enabledField.set(service, true);
        var limitField = UsageQuotaService.class.getDeclaredField("dailyTokenLimit");
        limitField.setAccessible(true);
        limitField.setLong(service, 1000L);
    }

    private void loginAs(String username) {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                new User(username, "pwd", List.of(new SimpleGrantedAuthority("ROLE_USER"))),
                null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Redis 快路径超限：直接 429，不查 DB")
    void redisFastPathRejects() {
        when(redisCacheService.get(anyString())).thenReturn("1000");

        BizException e = assertThrows(BizException.class, () -> service.checkQuota(1L));
        assertEquals(429, e.getCode());
        verifyNoInteractions(llmCallLogMapper);
    }

    @Test
    @DisplayName("Redis 未命中回源 DB：超限 429 并回填缓存")
    void dbPathRejectsAndBackfills() {
        when(redisCacheService.get(anyString())).thenReturn(null);
        when(llmCallLogMapper.sumUserTokensOfDay(eq(1L), any())).thenReturn(1500L);

        BizException e = assertThrows(BizException.class, () -> service.checkQuota(1L));
        assertEquals(429, e.getCode());
        verify(redisCacheService).set(anyString(), eq("1500"), any());
    }

    @Test
    @DisplayName("未超限：放行（无异常）")
    void underLimitPasses() {
        when(redisCacheService.get(anyString())).thenReturn("500");

        assertDoesNotThrow(() -> service.checkQuota(1L));
    }

    @Test
    @DisplayName("配额开关关闭：放行（不查 Redis/DB）")
    void disabledPasses() throws Exception {
        var enabledField = UsageQuotaService.class.getDeclaredField("enabled");
        enabledField.setAccessible(true);
        enabledField.set(service, false);

        assertDoesNotThrow(() -> service.checkQuota(1L));
        verifyNoInteractions(redisCacheService, llmCallLogMapper);
    }

    @Test
    @DisplayName("匿名请求（userId=null）：闸门放行（认证层负责拦截）")
    void anonymousPasses() {
        assertDoesNotThrow(() -> service.checkQuota(null));
        verifyNoInteractions(redisCacheService, llmCallLogMapper);
    }
}
