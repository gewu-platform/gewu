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

    /** V2.13.0 收尾 #8：本条生成耗时毫秒（成本/延迟同屏） */
    private Long latencyMs;

    /** V2.13.0 收尾 #8：输入 token（null=链路未透出） */
    private Integer promptTokens;

    /** V2.13.0 收尾 #8：输出 token */
    private Integer completionTokens;

    /** V2.13.0 收尾 #3：词法反幻觉信号（refusal 类拒答回答中出现具体事实模式=true；仅标记不改门禁） */
    private Boolean hallucinationSignal;
}
