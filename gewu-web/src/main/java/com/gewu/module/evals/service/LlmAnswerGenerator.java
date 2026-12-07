package com.gewu.module.evals.service;

import com.gewu.module.agent.service.AgentService;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.knowledge.service.KnowledgeLibraryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/**
 * V2.12.0 R4 T4.2：真实 LLM 回答生成器（默认 Bean）。
 *
 * <p>链路：hybridSearch 检索 top-N 语境注入 → {@link AgentService#chatSimple}
 * （真实回答链路，走 AgentService 同源模型解析与 llm_monitor 埋点）。</p>
 *
 * <p>仅管理端点 POST /api/evals/run-answer（ADMIN）触发真实 LLM 消耗；
 * 单测/无 LLM 环境经 {@code gewu.evals.answer-generator=stub} 切换
 * {@link StubAnswerGenerator}，或直接向 {@link AnswerEvalService} 注入 stub。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "gewu.evals.answer-generator", havingValue = "llm", matchIfMissing = true)
public class LlmAnswerGenerator implements AnswerGenerator {

    private final KnowledgeBaseService knowledgeBaseService;
    private final AgentService agentService;

    /** 语境检索条数（与检索评测 recall@4 窗口对齐） */
    @Value("${gewu.evals.answer-rag-top-k:4}")
    private int ragTopK;

    /** V2.13.0 R1/T1：评测生成温度（确定性优先，默认 0；与对话链路 0.7 解耦） */
    @Value("${gewu.evals.answer-temperature:0.0}")
    private Double answerTemperature;

    @Override
    public String generate(String query) {
        String context;
        try {
            // V2.14.0 R4：评测生成语境固定限定评测库
            context = knowledgeBaseService.hybridSearchInLibraries(
                    query, List.of(KnowledgeLibraryService.EVALS_LIBRARY_ID), Math.max(1, ragTopK), null).stream()
                    .map(r -> "《" + r.getDocumentName() + "》：" + r.getContent())
                    .collect(Collectors.joining("\n\n"));
        } catch (Exception e) {
            // 检索失败降级为无语境直答（回答质量下降会在门禁中体现，不掩盖）
            log.warn("[evals][answer] 语境检索失败（降级直答）：{}", e.getMessage());
            context = "";
        }
        String systemPrompt = "你是格物平台的评测回答器。请仅依据以下知识库资料回答用户问题，"
                + "用事实性陈述完整覆盖问题涉及的要点，不要编造资料未提及的内容。"
                + (context.isBlank() ? "" : "\n\n【知识库资料】\n" + context);
        long t0 = System.currentTimeMillis();
        // V2.13.0 R1/T1：评测生成走 temperature 覆写实例（确定性），对话链路模型实例零影响
        AgentService.AgentResult result = agentService.chatSimple(query, systemPrompt, null, null, answerTemperature);
        long latency = System.currentTimeMillis() - t0;
        String answer = result == null || result.getFinalAnswer() == null ? "" : result.getFinalAnswer();
        // V2.13.0 收尾 #8：token/延迟由 generateWithMetrics 透出，generate 保留旧签名兼容
        lastMetrics = new GenerationMetrics(answer,
                result == null ? null : result.getPromptTokens(),
                result == null ? null : result.getCompletionTokens(), latency);
        return answer;
    }

    /** 最近一次生成的指标（#8：generate 单参入口的透出通道，线程安全由评测串行调用保证） */
    private volatile GenerationMetrics lastMetrics;

    @Override
    public GenerationMetrics generateWithMetrics(String query) {
        generate(query);
        GenerationMetrics m = lastMetrics;
        return m != null ? m : new GenerationMetrics("", null, null, 0L);
    }

    @Override
    public String mode() {
        return "llm";
    }
}
