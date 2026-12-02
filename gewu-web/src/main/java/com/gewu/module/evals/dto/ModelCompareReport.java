package com.gewu.module.evals.dto;

import lombok.Data;

import java.util.List;

/**
 * V2.13.0 收尾 #7：模型 A/B 对比报告（同黄金集双模型生成 + pairwise 择优）。
 */
@Data
public class ModelCompareReport {

    private String modelA;
    private String modelB;
    private int total;

    /** pairwise 胜负统计（judge 降级的 case 计入 ties 与 judgeDegradedCount） */
    private int winsA;
    private int winsB;
    private int ties;
    private int judgeDegradedCount;

    /** 要点召回均值（每模型全集平均） */
    private double meanRecallA;
    private double meanRecallB;

    private List<CompareCaseResult> results;

    @Data
    public static class CompareCaseResult {
        private String id;
        private String query;
        /** A 模型要点召回（0-1） */
        private double recallA;
        /** B 模型要点召回 */
        private double recallB;
        /** judge 择优：A / B / TIE（judge 降级时 TIE 并计入 judgeDegradedCount） */
        private String preference;
    }
}
