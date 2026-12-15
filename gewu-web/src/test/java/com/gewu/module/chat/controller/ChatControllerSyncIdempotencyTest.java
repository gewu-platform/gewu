package com.gewu.module.chat.controller;

import com.gewu.common.GlobalExceptionHandler;
import com.gewu.client.LangChain4jConfig;
import com.gewu.module.chat.service.CommandService;
import com.gewu.module.chat.service.ContextCompactService;
import com.gewu.module.chat.service.ConversationService;
import com.gewu.module.chat.service.StreamProgressService;
import com.gewu.module.monitor.service.UsageQuotaService;
import com.gewu.module.chat.service.ChatAttachmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.17.5/F-幂等：同步路径 /api/chat/message 补齐 clientMsgId 去重（此前仅流式路径有）。
 *
 * <p>语义与流式一致：窗口内同 ID 重复 POST 拒收（400）、未携带 ID 放行（旧客户端兼容）、
 * 重复拒收发生在配额闸门前（不耗配额）。</p>
 */
@ExtendWith(MockitoExtension.class)
class ChatControllerSyncIdempotencyTest {

    @Mock
    private ConversationService conversationService;

    @Mock
    private StreamProgressService streamProgressService;

    @Mock
    private UsageQuotaService usageQuotaService;

    @Mock
    private ContextCompactService contextCompactService;

    @Mock
    private CommandService commandService;

    @Mock
    private ChatAttachmentService attachmentService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() throws Exception {
        var ctor = ChatController.class.getDeclaredConstructors()[0];
        Object[] args = new Object[ctor.getParameterCount()];
        Class<?>[] types = ctor.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            if (types[i] == ConversationService.class) args[i] = conversationService;
            else if (types[i] == StreamProgressService.class) args[i] = streamProgressService;
            else if (types[i] == UsageQuotaService.class) args[i] = usageQuotaService;
            else if (types[i] == ContextCompactService.class) args[i] = contextCompactService;
            else if (types[i] == CommandService.class) args[i] = commandService;
            else if (types[i] == ChatAttachmentService.class) args[i] = attachmentService;
            else args[i] = mock(types[i]);
        }
        ctor.setAccessible(true);
        var controller = (ChatController) ctor.newInstance(args);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        lenient().when(usageQuotaService.resolveCurrentUserId()).thenReturn(1L);
        lenient().when(usageQuotaService.isCurrentUserAdmin()).thenReturn(true);
        lenient().when(conversationService.sendTextMessage(
                anyString(), anyString(), any(), anyString(), any(), any(), any()))
                .thenReturn("回复");
        // 模型校验：langChain4jConfig 为泛 mock，getModels() 返回空 map 会 400 未知模型——
        // 需要让目标模型命中；直接 stub getModels/getActiveModel
        LangChain4jConfig cfg = (LangChain4jConfig) findArg(ctor, args, LangChain4jConfig.class);
        var mc = new LangChain4jConfig.ModelConfig();
        mc.setCapability("text");
        lenient().when(cfg.getModels()).thenReturn(java.util.Map.of("test-model", mc));
        lenient().when(cfg.getActiveModel()).thenReturn("test-model");
    }

    private Object findArg(java.lang.reflect.Constructor<?> ctor, Object[] args, Class<?> type) {
        Class<?>[] types = ctor.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            if (types[i] == type) return args[i];
        }
        throw new IllegalArgumentException("no arg of type " + type);
    }

    @Test
    @DisplayName("同步路径：重复 clientMsgId → 400 拒收，不触达对话服务")
    void duplicateClientMsgIdRejected() throws Exception {
        when(streamProgressService.tryRegisterClientMsgId("dup-1")).thenReturn(false);
        mockMvc.perform(post("/api/chat/message")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"s-1\",\"message\":\"你好\",\"clientMsgId\":\"dup-1\"}"))
                .andExpect(status().isBadRequest());
        verify(conversationService, never()).sendTextMessage(
                anyString(), anyString(), any(), anyString(), any(), any(), any());
    }

    @Test
    @DisplayName("同步路径：首次 clientMsgId → 放行")
    void firstClientMsgIdPasses() throws Exception {
        when(streamProgressService.tryRegisterClientMsgId("new-1")).thenReturn(true);
        mockMvc.perform(post("/api/chat/message")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"s-1\",\"message\":\"你好\",\"clientMsgId\":\"new-1\"}"))
                .andExpect(status().isOk());
        verify(conversationService, times(1)).sendTextMessage(
                eq("s-1"), eq("你好"), any(), anyString(), eq(1L), any(), any());
    }

    @Test
    @DisplayName("同步路径：未携带 clientMsgId（旧客户端）→ 放行")
    void noClientMsgIdBackwardCompatible() throws Exception {
        when(streamProgressService.tryRegisterClientMsgId(isNull())).thenReturn(true);
        mockMvc.perform(post("/api/chat/message")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"s-1\",\"message\":\"你好\"}"))
                .andExpect(status().isOk());
    }
}
