package com.gewu.module.chat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.client.LangChain4jConfig;
import com.gewu.module.chat.entity.ChatMessage;
import com.gewu.module.chat.entity.ChatSession;
import com.gewu.module.chat.mapper.ChatMessageMapper;
import com.gewu.module.chat.mapper.ChatSessionMapper;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.17.x/M-10：工具输出感知压缩——toolCalls 轨迹入 transcript（此前摘要完全看不到工具结果）。
 */
@ExtendWith(MockitoExtension.class)
class ContextCompactToolTraceTest {

    @Mock
    private ChatSessionMapper sessionMapper;

    @Mock
    private ChatMessageMapper messageMapper;

    @Mock
    private LangChain4jConfig langChain4jConfig;

    @Mock
    private com.gewu.module.user.service.UserSettingService userSettingService;

    @Mock
    private com.gewu.module.monitor.mapper.LlmCallLogMapper lastCallMapper;

    private ContextCompactService service;

    private String capturedPrompt;
    private ChatModel chatModel;

    @BeforeEach
    void setUp() {
        // MyBatis-Plus lambda 列缓存初始化（纯单测无 Spring 容器，LambdaUpdateWrapper 需要表元数据）
        var assistant = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        var mapperAssistant = new org.apache.ibatis.builder.MapperBuilderAssistant(assistant, "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(mapperAssistant, ChatSession.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(mapperAssistant, ChatMessage.class);

        service = new ContextCompactService(sessionMapper, lastCallMapper, messageMapper,
                mock(com.gewu.module.memory.service.MemoryFlushService.class),
                langChain4jConfig, userSettingService);
        // 自调用事务代理：测试直接注入自身引用
        org.springframework.test.util.ReflectionTestUtils.setField(service, "selfProxy", service);
        // mock 激活 chat 模型：捕获 prompt，返回固定摘要
        chatModel = mock(ChatModel.class);
        when(chatModel.chat(any(UserMessage.class))).thenAnswer(inv -> {
            UserMessage um = inv.getArgument(0);
            capturedPrompt = um.singleText();
            return ChatResponse.builder()
                    .aiMessage(dev.langchain4j.data.message.AiMessage.from("【任务目标】测试摘要"))
                    .build();
        });
        lenient().when(langChain4jConfig.getActiveChatModel()).thenReturn(chatModel);
    }

    private ChatMessage msg(long id, String role, String content, String toolCalls) {
        ChatMessage m = new ChatMessage();
        m.setId(id);
        m.setSessionId("s-1");
        m.setRole(role);
        m.setContent(content);
        m.setToolCalls(toolCalls);
        m.setCompressed(0);
        m.setCreateTime(LocalDateTime.now());
        return m;
    }

    @Test
    @DisplayName("带 toolCalls 的消息：工具轨迹入 transcript（工具名/输入/结果均可见）")
    void toolTraceIncluded() {
        when(sessionMapper.selectById("s-1")).thenReturn(new ChatSession());
        String toolCalls = "[{\"tool\":\"search\",\"input\":{\"query\":\"格物\"},"
                + "\"result\":\"检索到 3 条相关文档，第一条标题为《格物架构》\"}]";
        when(messageMapper.selectList(any())).thenReturn(List.of(
                msg(1, "user", "帮我查格物架构", null),
                msg(2, "assistant", "已为你检索", toolCalls),
                msg(3, "user", "第二条是什么", null)
        ));
        ChatSession session = sessionMapper.selectById("s-1");
        session.setContextSummary(null);

        String summary = service.compact("s-1", 1L, 1); // keepRecent=1：前 2 条进压缩

        ArgumentCaptor<UserMessage> captor = ArgumentCaptor.forClass(UserMessage.class);
        verify(chatModel).chat(captor.capture());
        String prompt = captor.getValue().singleText();
        assertThat(prompt).contains("工具[search]");
        assertThat(prompt).contains("格物");
        assertThat(prompt).contains("检索到 3 条相关文档");
        assertThat(summary).isEqualTo("【任务目标】测试摘要");
    }

    @Test
    @DisplayName("超长工具结果：头部+尾部保留，中间省略")
    void longResultHeadTail() {
        when(sessionMapper.selectById("s-1")).thenReturn(new ChatSession());
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 500; i++) big.append("X");
        String toolCalls = "[{\"tool\":\"export\",\"input\":{},\"result\":\"" + big + "\"}]";
        when(messageMapper.selectList(any())).thenReturn(List.of(
                msg(1, "user", "导出数据", null),
                msg(2, "assistant", "导出完成", toolCalls)
        ));

        service.compact("s-1", 1L, 0);

        verify(chatModel).chat(any(UserMessage.class));
        assertThat(capturedPrompt).contains("…[省略]…");
        assertThat(capturedPrompt).contains("XX"); // 头部保留
    }

    @Test
    @DisplayName("无 toolCalls 的消息：transcript 不含工具行")
    void noToolTraceNoLine() {
        when(sessionMapper.selectById("s-1")).thenReturn(new ChatSession());
        when(messageMapper.selectList(any())).thenReturn(List.of(
                msg(1, "user", "纯文本对话", null)
        ));

        service.compact("s-1", 1L, 0);

        assertThat(capturedPrompt).doesNotContain("工具[");
    }
}
