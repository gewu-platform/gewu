package com.gewu.module.workflow.node;

import com.gewu.client.LangChain4jConfig;
import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * llm 节点：复用现有模型调用入口（gewu-client LangChain4jConfig 动态工厂）。
 *
 * <p>必须 POST：工厂产出的 ChatModel 为 langchain4j OpenAI 兼容客户端，
 * 其 chat() 调用底层固定以 HTTP POST 访问 /chat/completions 端点；
 * 本节点不自行发起 GET 或拼 URL 请求。模型未指定时回退当前激活模型。</p>
 *
 * <p>config：prompt（模板，必填）/ systemPrompt（可选）/ modelId（可选）。</p>
 */
@Component
@RequiredArgsConstructor
public class LlmNodeHandler implements WorkflowNodeHandler {

    private final LangChain4jConfig langChain4jConfig;

    @Override
    public String type() {
        return "llm";
    }

    @Override
    public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
        String prompt = ctx.render(node.cfgString("prompt"));
        if (prompt.isBlank()) {
            throw new IllegalArgumentException("llm 节点 [" + node.getId() + "] 缺少 prompt 配置");
        }
        String modelId = node.cfgString("modelId");
        ChatModel model = langChain4jConfig.getChatModel(
                modelId != null && !modelId.isBlank() ? modelId : langChain4jConfig.getActiveModel());

        List<ChatMessage> messages = new ArrayList<>();
        String systemPrompt = node.cfgString("systemPrompt");
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(SystemMessage.from(ctx.render(systemPrompt)));
        }
        messages.add(UserMessage.from(prompt));

        ChatRequest request = ChatRequest.builder().messages(messages).build();
        ChatResponse response = model.chat(request);
        return response.aiMessage().text();
    }
}
