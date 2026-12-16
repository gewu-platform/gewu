package com.gewu.module.workflow.node;

import com.gewu.client.LangChain4jConfig;
import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.data.message.AiMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * V2.20.0/F-2.3：classifier 节点——LLM 分类路由。
 */
class ClassifierNodeHandlerTest {

    private LangChain4jConfig config;
    private ChatModel model;
    private ClassifierNodeHandler handler;

    @BeforeEach
    void setUp() {
        config = mock(LangChain4jConfig.class);
        model = mock(ChatModel.class);
        when(config.getActiveModel()).thenReturn("m1");
        when(config.getChatModel(anyString())).thenReturn(model);
        handler = new ClassifierNodeHandler(config);
    }

    @SuppressWarnings("unchecked")
    private void stubChat(String answer) {
        ChatResponse resp = mock(ChatResponse.class);
        AiMessage msg = mock(AiMessage.class);
        when(msg.text()).thenReturn(answer);
        when(resp.aiMessage()).thenReturn(msg);
        when(model.chat(any(ChatRequest.class))).thenReturn(resp);
    }

    private WorkflowNodeDef node(List<String> categories, String input, String systemPrompt) {
        WorkflowNodeDef n = new WorkflowNodeDef();
        n.setId("n-cls");
        n.setType("classifier");
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("categories", categories);
        if (input != null) cfg.put("input", input);
        if (systemPrompt != null) cfg.put("systemPrompt", systemPrompt);
        n.setConfig(cfg);
        return n;
    }

    @Test
    @DisplayName("type = classifier")
    void typeIsClassifier() {
        assertEquals("classifier", handler.type());
    }

    @Test
    @DisplayName("缺 categories → IllegalArgumentException")
    void missingCategoriesRejected() {
        var ctx = new WorkflowContext(Map.of("query", "x"));
        assertThrows(IllegalArgumentException.class,
                () -> handler.execute(new WorkflowNodeDef(), ctx));
    }

    @Test
    @DisplayName("输出精确等于候选 → 归一返回该类别")
    void exactCategoryAnswer() {
        stubChat("售后");
        var ctx = new WorkflowContext(Map.of("query", "怎么退款"));
        assertEquals("售后", handler.execute(node(List.of("售前", "售后"), null, null), ctx));
    }

    @Test
    @DisplayName("输出带噪声（标点/引号/前缀）→ contains 归一")
    void noisyAnswerNormalized() {
        stubChat("分类结果：「售后」");
        var ctx = new WorkflowContext(Map.of("query", "怎么退款"));
        assertEquals("售后", handler.execute(node(List.of("售前", "售后"), null, null), ctx));
    }

    @Test
    @DisplayName("候选含相同子串 → 第一个匹配候选优先（声明顺序）")
    void overlappingCategoriesFirstWins() {
        stubChat("售前咨询");
        var ctx = new WorkflowContext(Map.of("query", "介绍一下产品"));
        assertEquals("售前", handler.execute(node(List.of("售前", "售前咨询"), null, null), ctx));
    }

    @Test
    @DisplayName("输出不在候选 → IllegalStateException")
    void unmatchableAnswerRejected() {
        stubChat("我不知道");
        var ctx = new WorkflowContext(Map.of("query", "x"));
        assertThrows(IllegalStateException.class,
                () -> handler.execute(node(List.of("A", "B"), null, null), ctx));
    }

    @Test
    @DisplayName("input 模板渲染 + systemPrompt 透传（验证 messages 构成）")
    void promptComposition() {
        stubChat("A");
        var ctx = new WorkflowContext(Map.of("query", "问题内容"));
        handler.execute(node(List.of("A", "B"), "{{query}}", "严格分类"), ctx);

        var captor = org.mockito.ArgumentCaptor.forClass(ChatRequest.class);
        verify(model).chat(captor.capture());
        var messages = captor.getValue().messages();
        assertEquals(2, messages.size());
        assertTrue(messages.get(0).toString().contains("严格分类"), "systemPrompt 应透传");
        assertTrue(messages.get(1).toString().contains("问题内容"), "input 模板应渲染");
        assertTrue(messages.get(1).toString().contains("A、B"), "候选类别应注入约束");
    }

    @Test
    @DisplayName("input 缺省 → {{query}}")
    void defaultInputIsQuery() {
        stubChat("A");
        var ctx = new WorkflowContext(Map.of("query", "默认输入"));
        handler.execute(node(List.of("A", "B"), null, null), ctx);
        var captor = org.mockito.ArgumentCaptor.forClass(ChatRequest.class);
        verify(model).chat(captor.capture());
        assertTrue(captor.getValue().messages().get(0).toString().contains("默认输入"));
    }
}
