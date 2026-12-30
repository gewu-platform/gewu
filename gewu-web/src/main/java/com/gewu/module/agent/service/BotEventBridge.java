package com.gewu.module.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.module.agent.entity.BotTrigger;
import com.gewu.module.agent.event.AgentEventBus;
import com.gewu.module.agent.mapper.BotTriggerMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Bot 事件订阅桥（V3.0.0 R10/TR1+TR2）——启动时把 event 型触发器挂到 {@link AgentEventBus}。
 * 事件到达 → 渲染 prompt_template（{event} 占位）→ BotExecutionService.invoke。
 * 运行期新建/启停触发器由管理端点同步订阅表（首次版本：重启生效 + 创建时即时挂载）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BotEventBridge {

    private final AgentEventBus eventBus;
    private final BotTriggerMapper triggerMapper;
    private final BotExecutionService botExecutionService;

    @PostConstruct
    void subscribeInitial() {
        // 启动时扫描全部 event 型启用触发器并挂载（进程内；多实例各挂各的，触发去重由 invoke 幂等消费语义兜底）
        try {
            List<BotTrigger> triggers = triggerMapper.selectList(new LambdaQueryWrapper<BotTrigger>()
                    .eq(BotTrigger::getTriggerType, "event")
                    .eq(BotTrigger::getEnabled, 1));
            for (BotTrigger t : triggers) {
                mount(t);
            }
            log.info("[BotEventBridge] event 触发器挂载完成：{} 个", triggers.size());
        } catch (Exception e) {
            log.warn("[BotEventBridge] 启动挂载失败（事件触发暂不可用，调度/手动不受影响）：err={}", e.getMessage());
        }
    }

    /** 管理端创建/启用 event 触发器后即时挂载 */
    public void mount(BotTrigger trigger) {
        if (trigger == null || !"event".equals(trigger.getTriggerType()) || trigger.getEventType() == null) {
            return;
        }
        eventBus.subscribe(trigger.getEventType(), event -> {
            String task = renderPrompt(trigger, event);
            try {
                botExecutionService.invoke(trigger.getBotId(),
                        "event:" + trigger.getEventType(), task);
                botExecutionService.markTriggerRun(trigger.getId());
            } catch (Exception e) {
                log.warn("[BotEventBridge] 事件触发 Bot 失败（隔离）：bot={}, type={}, err={}",
                        trigger.getBotId(), trigger.getEventType(), e.getMessage());
            }
        });
    }

    static String renderPrompt(BotTrigger trigger, AgentEventBus.AgentEvent event) {
        String tpl = trigger.getPromptTemplate();
        String base = (tpl == null || tpl.isBlank())
                ? "收到事件 [" + trigger.getEventType() + "]，请按职责处理。"
                : tpl;
        return base.replace("{event}", event == null ? "" : String.valueOf(event.content()))
                .replace("{eventType}", trigger.getEventType() == null ? "" : trigger.getEventType())
                .replace("{agentId}", event == null ? "" : String.valueOf(event.agentId()));
    }
}
