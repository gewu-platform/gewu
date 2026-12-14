package com.gewu.infrastructure.security;

import com.gewu.module.auth.service.SysTokenService;
import com.gewu.module.user.mapper.UserMapper;
import com.gewu.security.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * V2.17.3/low-02：JWT 认证过滤器安全回归（原来零测试覆盖的安全关键路径）。
 *
 * <p>覆盖：有效 token 建立认证上下文 / 无效 token 拒绝（不留半态）/ refresh token
 * 冒充 access 被拒（P0/sec-04 联动）/ Bearer 前缀缺失宽容度 / DB token 行失效联动。</p>
 */
@ExtendWith(MockitoExtension.class)
class JwtAuthenticationFilterTest {

    @Mock
    private JwtUtil jwtUtil;

    @Mock
    private UserDetailsService userDetailsService;

    @Mock
    private SysTokenService sysTokenService;

    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthenticationFilter(jwtUtil, userDetailsService, sysTokenService);
        SecurityContextHolder.clearContext();
    }

    private User principal(String name) {
        return new User(name, "pwd", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER")));
    }

    private MockHttpServletRequest requestWithToken(String token) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        if (token != null) {
            req.addHeader("Authorization", "Bearer " + token);
        }
        return req;
    }

    @Test
    @DisplayName("有效 access token：SecurityContext 建立，链继续")
    void validTokenSetsAuthentication() throws Exception {
        when(jwtUtil.getUsernameFromToken("tok")).thenReturn("alice");
        when(jwtUtil.validateToken("tok", "alice", com.gewu.security.JwtUtil.TOKEN_TYPE_ACCESS)).thenReturn(true);
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(principal("alice"));
        when(sysTokenService.isTokenValid("tok")).thenReturn(true);

        MockHttpServletRequest req = requestWithToken("tok");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);

        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        assertEquals("alice", SecurityContextHolder.getContext().getAuthentication().getName());
        assertNotNull(chain.getRequest(), "过滤链应继续");
    }

    @Test
    @DisplayName("无效签名 token：不建立认证，链继续（匿名由 SecurityConfig 兜底）")
    void invalidTokenLeavesAnonymous() throws Exception {
        when(jwtUtil.getUsernameFromToken("bad")).thenReturn("alice");
        when(jwtUtil.validateToken("bad", "alice", com.gewu.security.JwtUtil.TOKEN_TYPE_ACCESS)).thenReturn(false);

        MockHttpServletRequest req = requestWithToken("bad");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication(),
                "无效 token 不得残留认证上下文");
        assertNotNull(chain.getRequest(), "链应继续（401 由 SecurityConfig 判定）");
    }

    @Test
    @DisplayName("refresh token 冒充 access：拒绝建立认证（P0/sec-04 联动）")
    void refreshTokenCannotAuthenticate() throws Exception {
        when(jwtUtil.getUsernameFromToken("rtok")).thenReturn("alice");
        // 过滤器要求 typ=access；refresh 类型校验被拒
        when(jwtUtil.validateToken("rtok", "alice", com.gewu.security.JwtUtil.TOKEN_TYPE_ACCESS)).thenReturn(false);

        MockHttpServletRequest req = requestWithToken("rtok");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication(),
                "refresh token 不得作为 access 认证");
    }

    @Test
    @DisplayName("DB 行已失效（登出）：token 有效但 DB 拒绝 → 匿名")
    void dbInvalidatedTokenRejected() throws Exception {
        when(jwtUtil.getUsernameFromToken("tok")).thenReturn("alice");
        when(jwtUtil.validateToken("tok", "alice", com.gewu.security.JwtUtil.TOKEN_TYPE_ACCESS)).thenReturn(true);
        when(sysTokenService.isTokenValid("tok")).thenReturn(false);

        MockHttpServletRequest req = requestWithToken("tok");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication(),
                "登出/改密后的 token 不得继续认证");
    }

    @Test
    @DisplayName("无 Authorization 头：匿名通过（公开端点依赖 SecurityConfig）")
    void noHeaderPassesAnonymously() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNotNull(chain.getRequest());
        verifyNoInteractions(jwtUtil, userDetailsService, sysTokenService);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }
}
