package com.gewu.module.evals.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * V2.12.0 R1 T1.2/T1.3：检索评测报告。
 *
 * <p>报告必须标注本次实际生效的检索路径（vectorPath: available / degraded），
 * 供门禁按路径分层比对（向量路可用性翻转不误报）。</p>
 */
@Data
public class EvalReport {

    /** 宏观检索路径：vector（向量路可用，全路径）或 bm25-only（向量路降级） */
    private String pathMode;

    /** 向量路可用性判定说明（探测方法与失败原因） */
    private String vectorPathDetail;

    /** 本次运行时间戳（ISO-8601） */
    private String timestamp;

    /** 用例文件名 */
    private String caseFile;

    /** 用例总数 */
    private int total;

    /** recall@4（窗口内命中数 / 期望数，0-1） */
    private double recallAt4;

    /** MRR（0-1） */
    private double mrr;

    /** 分场景统计：category -> [recall@4, mrr, caseCount] */
    private Map<String, List<Double>> categoryStats;

    /** 基线比对结果；本次写入基线时为 null */
    private BaselineComparison baselineComparison;

    /** 单条结果 */
    private List<EvalCaseResult> results;

    /**
     * 基线比对结论（T1.3 门禁）。
     */
    @Data
    public static class BaselineComparison {

        /** baseline.json 中该路径层基线的生成时间 */
        private String baselineTimestamp;

        /** 基线 recall@4 */
        private double baselineRecallAt4;

        /** 基线 MRR */
        private double baselineMrr;

        /** recall@4 绝对下降（基线 - 本次，负数=提升） */
        private double recallDrop;

        /** 门禁阈值：recall@4 下降超过该比例（默认 0.05）判失败 */
        private double threshold;

        /** 门禁是否通过 */
        private boolean passed;

        /** 未达标用例明细（top-4 窗口丢失期望命中的用例 id） */
        private List<String> regressedCaseIds;
    }
}
