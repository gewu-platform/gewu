package com.gewu.module.chat.controller;

import com.gewu.client.LangChain4jConfig;
import com.gewu.common.GlobalExceptionHandler;
import com.gewu.module.chat.service.ContextCompactService;
import com.gewu.module.chat.service.ConversationService;
import com.gewu.module.monitor.service.UsageQuotaService;
import com.gewu.module.user.service.UserSettingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.17.6 越权矩阵第二批：sec-05 全局模型切换仅 ADMIN。
 */
@ExtendWith(MockitoExtension.class)
class ChatSettingsControllerAuthzTest {

    @Mock
    private ConversationService conversationService;

    @Mock
    private ContextCompactService contextCompactService;

    @Mock
    private UserSettingService userSettingService;

    @Mock
    private LangChain4jConfig langChain4jConfig;

    @Mock
    private UsageQuotaService usageQuotaService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ChatSettingsController(
                        conversationService, contextCompactService, userSettingService,
                        mock(com.gewu.module.chat.service.ChatSessionService.class),
                        langChain4jConfig, usageQuotaService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("sec-05：ADMIN 切换全局模型放行（模型存在时）")
    void adminSwitchModelAllowed() throws Exception {
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(true);
        var mc = new LangChain4jConfig.ModelConfig();
        when(langChain4jConfig.getModels()).thenReturn(Map.of("m-1", mc));
        when(langChain4jConfig.getActiveModel()).thenReturn("m-0");

        mockMvc.perform(post("/api/chat/model")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"modelId\":\"m-1\"}"))
                .andExpect(status().isOk());
        verify(langChain4jConfig).setActiveModel("m-1");
    }

    @Test
    @DisplayName("sec-05：普通用户切换全局模型 → 403，不触达模型配置")
    void normalUserSwitchModelForbidden() throws Exception {
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(false);
        mockMvc.perform(post("/api/chat/model")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"modelId\":\"m-1\"}"))
                .andExpect(status().isForbidden());
        verify(langChain4jConfig, never()).setActiveModel(anyString());
    }
}
