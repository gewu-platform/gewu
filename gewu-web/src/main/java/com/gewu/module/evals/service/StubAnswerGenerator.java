package com.gewu.module.evals.service;

import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.knowledge.service.KnowledgeLibraryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/**
 * V2.12.0 R4 T4.2：测试 stub 回答生成器（无 LLM 依赖）。
 *
 * <p>形态：检索命中回显——把 hybridSearch top-2 chunk 原文拼接作为「回答」。
 * 黄金集期望要点均从语料推导（AnswerGoldenConsistencyTest 守卫），故命中语料即命中要点，
 * 该 stub 可作为无 LLM 环境下主链路（检索→生成器→计分→门禁）的确定性评测源。</p>
 *
 * <p>启用方式：{@code gewu.evals.answer-generator=stub}（测试 profile / 排障）；
 * 纯单测亦可直接 new {@link AnswerEvalService} 注入自定义 stub（可注入 mock/stub 约束）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "gewu.evals.answer-generator", havingValue = "stub")
public class StubAnswerGenerator implements AnswerGenerator {

    private final KnowledgeBaseService knowledgeBaseService;

    @Override
    public String generate(String query) {
        try {
            // V2.14.0 R4：stub 回显语境同样限定评测库
            List<KnowledgeSearchResult> hits = knowledgeBaseService.hybridSearchInLibraries(
                    query, List.of(KnowledgeLibraryService.EVALS_LIBRARY_ID), 2, null);
            return hits.stream().map(KnowledgeSearchResult::getContent)
                    .collect(Collectors.joining("\n"));
        } catch (Exception e) {
            log.warn("[evals][answer-stub] 检索失败（回显空回答）：{}", e.getMessage());
            return "";
        }
    }

    @Override
    public String mode() {
        return "stub-retrieval-echo";
    }
}
