package com.gewu.module.chat.controller;

import com.gewu.common.BizException;
import com.gewu.common.GlobalExceptionHandler;
import com.gewu.client.LangChain4jConfig;
import com.gewu.module.chat.service.ConversationService;
import com.gewu.module.monitor.service.UsageQuotaService;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.chat.service.TokenUsageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.17.3 第二批 #4：越权矩阵——会话归属闸门（P0/sec-01 + P1/mid-06）。
 *
 * <p>覆盖 /session/{id}/stats、/messages：owner 放行 / ADMIN 放行 /
 * 他人会话 403（ensureAccessible 抛 403 BizException）/ 匿名 401。</p>
 */
@ExtendWith(MockitoExtension.class)
class ChatSessionControllerAuthzTest {

    @Mock
    private ConversationService conversationService;

    @Mock
    private TokenUsageService tokenUsageService;

    @Mock
    private AuditService auditService;

    @Mock
    private LangChain4jConfig langChain4jConfig;

    @Mock
    private UsageQuotaService usageQuotaService;

    private MockMvc mockMvc;

    private static final BizException FORBIDDEN =
            new BizException(403, "无权访问该会话");
    private static final BizException UNAUTHORIZED =
            new BizException(401, "请先登录");

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ChatSessionController(
                        conversationService, tokenUsageService, auditService, langChain4jConfig, usageQuotaService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private void stubAuth(Long userId, boolean admin) {
        when(usageQuotaService.resolveCurrentUserId()).thenReturn(userId);
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(admin);
    }

    @Test
    @DisplayName("stats：owner（userId 匹配）放行")
    void statsOwnerAllowed() throws Exception {
        stubAuth(2L, false);
        // ensureAccessible(id, 2, false) 不抛 → 归属通过
        mockMvc.perform(get("/api/chat/session/s-1/stats")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("stats：ADMIN bypass 放行")
    void statsAdminAllowed() throws Exception {
        stubAuth(1L, true);
        mockMvc.perform(get("/api/chat/session/s-1/stats")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("stats：他人会话 → ensureAccessible 抛 403 → HTTP 403")
    void statsForeignSessionForbidden() throws Exception {
        stubAuth(2L, false);
        when(conversationService.ensureAccessible(eq("s-1"), eq(2L), eq(false)))
                .thenThrow(FORBIDDEN);
        mockMvc.perform(get("/api/chat/session/s-1/stats")).andExpect(status().isForbidden());
        verify(tokenUsageService, never()).getSessionStats(anyString());
    }

    @Test
    @DisplayName("stats：未登录（userId=null）→ ensureAccessible 抛 401 → HTTP 401")
    void statsAnonymousUnauthorized() throws Exception {
        stubAuth(null, false);
        when(conversationService.ensureAccessible(eq("s-1"), isNull(), eq(false)))
                .thenThrow(UNAUTHORIZED);
        mockMvc.perform(get("/api/chat/session/s-1/stats")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("messages：他人会话 → 403，不返回消息列表")
    void messagesForeignSessionForbidden() throws Exception {
        stubAuth(2L, false);
        when(conversationService.ensureAccessible(eq("s-1"), eq(2L), eq(false)))
                .thenThrow(FORBIDDEN);
        mockMvc.perform(get("/api/chat/session/s-1/messages")).andExpect(status().isForbidden());
        verify(conversationService, never()).getSessionMessages(anyString());
    }
}
