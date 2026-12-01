package com.gewu.module.evals.dto;

import lombok.Data;

/**
 * V2.12.0 R1 T1.2：单条用例评测结果。
 */
@Data
public class EvalCaseResult {

    private String id;

    private String category;

    private String query;

    private int topK;

    /** 期望命中条数 */
    private int expectCount;

    /** top-4（或不足 4 时实际返回条数）窗口内命中条数 */
    private int hitCount;

    /** recall = hitCount / expectCount */
    private double recall;

    /** MRR 单条贡献：第一个期望命中的倒数排名；未命中为 0 */
    private double reciprocalRank;

    /** 第一个期望命中的排名（1 起；未命中 0） */
    private int firstHitRank;

    /** top1 结果的文档名（排查用，可为 null） */
    private String topResultDocName;
}
