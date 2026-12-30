package com.gewu.module.agent.tools;

import com.gewu.module.agent.dispatch.DispatchScope;
import com.gewu.module.agent.service.BotExecutionService;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * V3.0.0 R10/TR3：Agent 间消息互发工具（send_agent_message）——投递到目标 Agent/Bot 收件箱。
 *
 * <p>来源标识：派发上下文有 callerAgentId 时记 {@code agent:{id}}（子代理/编排），
 * 否则记 {@code agent:session}（主会话）。目标为 Bot 且配 inbox.message 事件触发器时
 * 立即唤起消费（BotExecutionService.deliver 内建）。风险级 SAFE（内部投递，无外部副作用）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentSendMessageTool {

    private final BotExecutionService botExecutionService;

    @Tool(name = "send_agent_message",
            value = "给另一个 Agent/Bot 发送消息（投递到其收件箱；Bot 收到后会自动被唤起处理）")
    public String send(@P("目标 Agent/Bot 的 id") String toAgentId,
                       @P("消息内容") String content) {
        if (toAgentId == null || toAgentId.isBlank() || content == null || content.isBlank()) {
            return "[send_agent_message] 参数不完整：需要 toAgentId 与 content";
        }
        String caller = "agent:session";
        var ctx = DispatchScope.current();
        if (ctx != null && ctx.getCallerAgentId() != null && !ctx.getCallerAgentId().isBlank()) {
            caller = "agent:" + ctx.getCallerAgentId();
        }
        Long id = botExecutionService.deliver(toAgentId, caller, content, ctx == null ? null : ctx.getParentSessionId());
        log.info("[send_agent_message] 已投递：to={}, from={}, messageId={}", toAgentId, caller, id);
        return String.format("已投递到 %s 的收件箱（messageId=%d）。", toAgentId, id);
    }
}
