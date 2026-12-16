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
 * V2.20.0/F-2.3：classifier 节点——LLM 分类路由（FastGPT 对标）。
 *
 * <p>与 llm 节点同源 {@code ChatModel} 调用，用分类 prompt 强约束输出类别词，
 * 输出写入上下文（缺省键 = 节点 id），下游条件边 {@code {{nodeId}} == '类别A'} 直接消费——
 * 边条件仍是唯一路由机制，节点只负责「产生类别值」，不越权改图遍历。</p>
 *
 * <p>config：input（模板，缺省 {{query}}）/ categories（必填，候选类别，
 * 也注入 prompt 约束）/ systemPrompt（可选）/ modelId（可选）。</p>
 */
@Component
@RequiredArgsConstructor
public class ClassifierNodeHandler implements WorkflowNodeHandler {

    static final String INSTRUCTION =
            "你是分类器。只输出以下候选类别之一，不要输出任何其他内容（包括标点、解释、引号）：";

    private final LangChain4jConfig langChain4jConfig;

    @Override
    public String type() {
        return "classifier";
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
        java.util.List<String> categories = node.cfgStringList("categories");
        if (categories == null || categories.isEmpty()) {
            throw new IllegalArgumentException("classifier 节点 [" + node.getId() + "] 缺少 categories 配置");
        }
        String inputTemplate = node.cfgString("input");
        String input = ctx.render(inputTemplate == null || inputTemplate.isBlank()
                ? "{{query}}" : inputTemplate);

        String systemPrompt = node.cfgString("systemPrompt");
        String base = INSTRUCTION + String.join("、", categories)
                + "。输入：" + input;
        String modelId = node.cfgString("modelId");
        ChatModel model = langChain4jConfig.getChatModel(
                modelId != null && !modelId.isBlank() ? modelId : langChain4jConfig.getActiveModel());

        List<ChatMessage> messages = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(SystemMessage.from(ctx.render(systemPrompt)));
        }
        messages.add(UserMessage.from(base));

        ChatRequest request = ChatRequest.builder().messages(messages).build();
        String raw = model.chat(request).aiMessage().text();
        String answer = raw == null ? "" : raw.trim();
        // 归一化：候选类别词在输出中出现即归一（防模型输出「类别A。」「「类别A」」等噪声）
        String hit = categories.stream()
                .filter(answer::contains)
                .findFirst()
                .orElse(null);
        if (hit == null) {
            throw new IllegalStateException("classifier 节点 [" + node.getId()
                    + "] 输出无法归入候选类别: " + answer);
        }
        return hit;
    }
}
