package com.gewu.module.evals.service;

import java.util.List;

/**
 * V2.12.0 R4 T4.2：LLM-as-judge 评分器接口（仅预留，本版不实现）。
 *
 * <p>取舍记录（V2.12.0-PLAN R4）：规则要点匹配优先（零外部服务、确定性、可门禁）；
 * LLM-as-judge 作可选实现——引入后实现本接口（按 query/期望要点/回答打 0-1 分并返回理由），
 * 经 {@code gewu.evals.answer-judge} 配置开关接入 {@link AnswerEvalService}
 * 的计分链路（未配置时恒走 {@link AnswerPointMatcher} 规则路径）。不引外部评审服务。</p>
 */
public interface AnswerJudge {

    /**
     * 对单条回答做要点级评分。
     *
     * @param query       黄金集用例 query
     * @param points      期望要点描述清单
     * @param answer      待评回答
     * @return 逐要点评分（0-1，顺序与 points 一致）
     */
    java.util.List<Double> score(String query, List<String> points, String answer);

    /** 评审模式标注（透出进报告） */
    String mode();
}
