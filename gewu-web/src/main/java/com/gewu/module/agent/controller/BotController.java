package com.gewu.module.agent.controller;

import com.gewu.common.R;
import com.gewu.module.agent.entity.AgentMessageInbox;
import com.gewu.module.agent.entity.BotTrigger;
import com.gewu.module.agent.mapper.AgentMessageInboxMapper;
import com.gewu.module.agent.service.BotEventBridge;
import com.gewu.module.agent.service.BotExecutionService;
import com.gewu.module.agent.service.BotTriggerService;
import com.gewu.infrastructure.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 自主 Bot 管理端点（V3.0.0 R10/TR2+TR3）——settings:manage ∨ agent:definitions:manage 闸门
 * （租户管理员可管本租户 Bot；Bot 创建沿用 AgentDefinition 端点 role='bot'，不做自主注册）。
 */
@RestController
@RequestMapping("/api/agent/bots")
@RequiredArgsConstructor
@PreAuthorize("hasAnyAuthority('settings:manage', 'agent:definitions:manage')")
public class BotController {

    private final BotTriggerService triggerService;
    private final BotExecutionService botExecutionService;
    private final BotEventBridge botEventBridge;
    private final AgentMessageInboxMapper inboxMapper;

    /** 触发器列表 */
    @GetMapping("/{botId}/triggers")
    public R<List<BotTrigger>> triggers(@PathVariable String botId) {
        return R.success(triggerService.listByBot(botId));
    }

    /** 新建触发器（event 型即时挂载到事件总线） */
    @PostMapping("/{botId}/triggers")
    public R<BotTrigger> createTrigger(@PathVariable String botId, @RequestBody BotTrigger req) {
        req.setBotId(botId);
        BotTrigger created = triggerService.create(req);
        botEventBridge.mount(created);
        return R.success(created);
    }

    /** 删除触发器（schedule 型同步清理调度行） */
    @DeleteMapping("/triggers/{triggerId}")
    public R<Void> deleteTrigger(@PathVariable Long triggerId) {
        triggerService.delete(triggerId);
        return R.success(null);
    }

    /** 启停触发器 */
    @PostMapping("/triggers/{triggerId}/{action}")
    public R<BotTrigger> toggleTrigger(@PathVariable Long triggerId, @PathVariable String action) {
        if (!"enable".equals(action) && !"disable".equals(action)) {
            return R.error(400, "action 仅支持 enable | disable");
        }
        return R.success(triggerService.setEnabled(triggerId, "enable".equals(action)));
    }

    /** 手动触发一轮（manual/event 语义） */
    @PostMapping("/{botId}/invoke")
    public R<Map<String, Object>> invoke(@PathVariable String botId,
                                         @RequestBody(required = false) Map<String, String> body) {
        String task = body != null ? body.get("task") : null;
        String auth = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication() != null
                ? org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getName()
                : "unknown";
        String runId = botExecutionService.invoke(botId, "manual:" + auth, task);
        return R.success(Map.of("runId", runId == null ? "" : runId));
    }

    /** 收件箱列表（按 Bot/Agent） */
    @GetMapping("/{agentId}/inbox")
    public R<List<AgentMessageInbox>> inbox(@PathVariable String agentId,
                                            @RequestParam(required = false) String status) {
        var qw = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AgentMessageInbox>()
                .eq(AgentMessageInbox::getToAgentId, agentId)
                .orderByDesc(AgentMessageInbox::getId)
                .last("LIMIT 200");
        if (status != null && !status.isBlank()) {
            qw.eq(AgentMessageInbox::getStatus, status);
        }
        return R.success(inboxMapper.selectList(qw));
    }

    /** 给 Bot/Agent 投递收件箱消息（TR3：用户 @提及 / 管理面直发） */
    @PostMapping("/{agentId}/inbox")
    public R<Map<String, Object>> deliver(@PathVariable String agentId,
                                          @RequestBody Map<String, String> body) {
        String content = body != null ? body.get("content") : null;
        if (content == null || content.isBlank()) {
            return R.error(400, "content 不能为空");
        }
        String auth = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication() != null
                ? org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getName()
                : "unknown";
        Long id = botExecutionService.deliver(agentId, "user:" + auth, content, body.get("sessionId"));
        return R.success(Map.of("messageId", id));
    }
}
