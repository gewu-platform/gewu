package com.gewu.module.evals.dto;

import lombok.Data;

import java.util.List;

/**
 * V2.12.0 R4 T4.2：回答质量评测单条结果。
 */
@Data
public class AnswerCaseResult {

    private String id;

    private String category;

    private String query;

    /** 期望要点总数 */
    private int totalPoints;

    /** 命中要点数 */
    private int hitPoints;

    /** 要点召回 = hitPoints / totalPoints（0-1） */
    private double recall;

    /** 未命中要点描述清单（排查用） */
    private List<String> missedPoints;

    /** 本次回答摘要（截断，排查用；不落基线） */
    private String answerPreview;

    /** V2.13.0 R3：LLM-as-judge 忠实度（0-1）；null=评审降级/未启用 */
    private Double faithfulness;

    /** V2.13.0 R3：LLM-as-judge 答切题度（0-1）；null=评审降级/未启用 */
    private Double relevance;
}
