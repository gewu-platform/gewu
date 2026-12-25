package com.gewu.module.chat.service;

import com.gewu.module.memory.service.MemoryCandidateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * MA2 记忆候选提交钩子（V2.23.0，sync/stream 两路汇合点调用）。
 *
 * <p>职责边界：本钩子只做「候选判定 + 提交」，不做提取（提取属后台 consolidation，MA4）——
 * 当前批次落候选的最小闭环：用户消息含偏好/约定类信号时提交原文候选，由 consolidation
 * 门控与合并。钩子任何异常静默降级，绝不阻塞回复路径。</p>
 *
 * <p>session-kind 门控在 {@link MemoryCandidateService#submit} 内执行；本钩子按会话归属
 * 判定 kind（chat/agent 交互会话 = interactive；cron/子Agent 链路不走本汇合点——
 * 调度执行与派生子会话不经过 saveExchangeAndStats 汇合点，天然被排除）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryCandidateHook {

    private final MemoryCandidateService candidateService;

    /**
     * 一轮对话完成后的候选提交入口。
     *
     * <p>候选信号（固定规则，MA4 模型判定前的粗筛——只看用户消息，防 AI 输出自我循环提取）：</p>
     * <ul>
     *   <li>偏好信号：喜欢/偏好/习惯/以后都/默认用/记住</li>
     *   <li>约定信号：约定/规范/规则/要求/必须/不要/别再/总是</li>
     * </ul>
     */
    public void onExchangeCompleted(String sessionId, Long userId, String userMessage, String replyText) {
        try {
            if (userId == null || userMessage == null || userMessage.isBlank()) {
                return;
            }
            // 防召回回路（MA6 前置）：候选只从用户消息提取，AI 回复内容结构性不进候选
            String msg = userMessage.trim();
            String category = classify(msg);
            if (category == null) {
                return;
            }
            candidateService.submit(userId, null, sessionId, "interactive",
                    "agent", msg, category, null);
        } catch (Exception e) {
            log.warn("[MA2] 记忆候选钩子异常（静默降级）：sessionId={}, err={}", sessionId, e.getMessage());
        }
    }

    /**
     * 固定规则粗筛：返回记忆类别（fact|preference|decision）或 null（非候选）。
     * 固定代码规则在前、模型判定在 consolidation 内（OpenClaw 原则 4：fixed checks, model judgment inside them）。
     */
    public static String classify(String msg) {
        if (msg == null || msg.isBlank()) {
            return null;
        }
        String lower = msg.toLowerCase();
        // 偏好类
        if (lower.contains("喜欢") || lower.contains("偏好") || lower.contains("习惯")
                || lower.contains("以后都") || lower.contains("默认用") || lower.contains("记住")
                || lower.contains("prefer")) {
            return "preference";
        }
        // 约定/决策类
        if (lower.contains("约定") || lower.contains("规范") || lower.contains("规则")
                || lower.contains("要求") || lower.contains("必须") || lower.contains("不要")
                || lower.contains("别再") || lower.contains("总是") || lower.contains("决定")) {
            return "decision";
        }
        return null;
    }
}
