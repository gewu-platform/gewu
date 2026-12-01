package com.gewu.module.evals.controller;

import com.gewu.common.R;
import com.gewu.module.evals.dto.EvalReport;
import com.gewu.module.evals.service.RetrievalEvalService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * V2.12.0 R1 T1.2：检索评测管理端点（仅 ROLE_ADMIN，SecurityConfig 强制）。
 *
 * <p>POST /api/evals/run?updateBaseline=true|false</p>
 * <ul>
 *   <li>默认（updateBaseline=false）：跑评测并与 baseline.json 同层基线比对，
 *       返回报告含 baselineComparison.passed —— 门禁自动化调用方以该字段为准</li>
 *   <li>updateBaseline=true：显式把本次结果写入基线快照（防顺手刷基线，操作留审计日志）</li>
 * </ul>
 */
@Slf4j
@RestController
@RequestMapping("/api/evals")
@RequiredArgsConstructor
public class EvalsController {

    private final RetrievalEvalService retrievalEvalService;
    private final com.gewu.module.evals.service.AnswerEvalService answerEvalService;

    @PostMapping("/run")
    public R<EvalReport> run(@RequestParam(defaultValue = "false") boolean updateBaseline) {
        try {
            EvalReport report = retrievalEvalService.run(updateBaseline);
            boolean passed = retrievalEvalService.gatePassed(report);
            log.info("[evals] /api/evals/run updateBaseline={} pathMode={} recall@4={} gatePassed={}",
                    updateBaseline, report.getPathMode(), report.getRecallAt4(), passed);
            return R.success(passed ? "评测完成，门禁通过（或无基线/写基线模式）" : "评测完成，门禁未通过", report);
        } catch (Exception e) {
            log.error("[evals] 评测执行失败", e);
            return R.error("评测执行失败: " + e.getMessage());
        }
    }

    /**
     * V2.12.0 R4 T4.2：回答质量评测（仅 ROLE_ADMIN，SecurityConfig 对 /api/evals/** 强制）。
     *
     * <p>POST /api/evals/run-answer?updateBaseline=true|false —— 本端点才走真实 LLM
     * （LlmAnswerGenerator：检索注入 + AgentService.chatSimple）；门禁指标
     * meanPointRecall 与 answer-golden-baseline.json 的 answer 层基线比对，
     * 阈值规则同检索门禁。</p>
     */
    @PostMapping("/run-answer")
    public R<com.gewu.module.evals.dto.AnswerEvalReport> runAnswer(
            @RequestParam(defaultValue = "false") boolean updateBaseline) {
        try {
            com.gewu.module.evals.dto.AnswerEvalReport report = answerEvalService.run(updateBaseline);
            boolean passed = answerEvalService.gatePassed(report);
            log.info("[evals] /api/evals/run-answer updateBaseline={} mode={} meanPointRecall={} gatePassed={}",
                    updateBaseline, report.getGeneratorMode(), report.getMeanPointRecall(), passed);
            return R.success(passed ? "回答质量评测完成，门禁通过（或无基线/写基线模式）"
                    : "回答质量评测完成，门禁未通过", report);
        } catch (Exception e) {
            log.error("[evals] 回答质量评测执行失败", e);
            return R.error("回答质量评测执行失败: " + e.getMessage());
        }
    }
}
