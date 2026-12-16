package com.gewu.module.knowledge.service;

import com.gewu.client.LangChain4jConfig;
import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * V2.18.0/F-1.1：Query 扩展（multiQuery 召回）单元测试。
 */
@ExtendWith(MockitoExtension.class)
class QueryExpansionServiceTest {

    @Mock
    private LangChain4jConfig langChain4jConfig;

    @Mock
    private ChatModel chatModel;

    private QueryExpansionService service;

    @BeforeEach
    void setUp() {
        service = new QueryExpansionService(langChain4jConfig);
        // @Value 字段手动 new 时为默认值（false/0）——测试显式开启
        service.enabled = true;
        service.maxQueries = 2;
        lenient().when(langChain4jConfig.getActiveChatModel()).thenReturn(chatModel);
    }

    @Test
    @DisplayName("正常改写：原始查询 + 2 条改写（去重、限数、去编号）")
    void expandReturnsOriginalPlusRewrites() {
        when(chatModel.chat(anyString())).thenReturn("1. 格物平台的架构设计是什么\n2. 格物系统技术架构与模块组成\n3. 第三条应被限数丢弃");
        List<String> out = service.expand("格物的架构是什么");
        assertEquals(3, out.size());
        assertEquals("格物的架构是什么", out.get(0));
        assertEquals("格物平台的架构设计是什么", out.get(1));
        assertEquals("格物系统技术架构与模块组成", out.get(2));
    }

    @Test
    @DisplayName("改写与原问重复：去重后不重复添加")
    void dedupesOriginal() {
        when(chatModel.chat(anyString())).thenReturn("格物的架构是什么\n格物架构设计");
        List<String> out = service.expand("格物的架构是什么");
        assertEquals(2, out.size());
    }

    @Test
    @DisplayName("模型异常：静默降级为仅原始查询")
    void failureDegradesToOriginal() {
        when(chatModel.chat(anyString())).thenThrow(new RuntimeException("HTTP 500"));
        assertEquals(List.of("原问"), service.expand("原问"));
    }

    @Test
    @DisplayName("关闭开关：仅原始查询，不调模型")
    void disabledReturnsOriginal() {
        service.enabled = false;
        assertEquals(List.of("原问"), service.expand("原问"));
    }

    @Test
    @DisplayName("空白输入/null 防御")
    void blankInputDefensive() {
        assertEquals(List.of("  "), service.expand("  "));
        assertTrue(service.expand(null).isEmpty());
    }

    @Test
    @DisplayName("空回复：仅原始查询")
    void blankReplyDegrades() {
        when(chatModel.chat(anyString())).thenReturn("   ");
        assertEquals(List.of("原问"), service.expand("原问"));
    }
}
