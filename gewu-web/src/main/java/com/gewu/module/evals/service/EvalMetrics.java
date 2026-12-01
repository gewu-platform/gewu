package com.gewu.module.evals.service;

import com.gewu.module.evals.dto.EvalCaseResult;

import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * V2.12.0 R1 T1.2：评测指标计算（纯函数，可单测）。
 *
 * <p>recall@k：窗口取 min(k, 实际返回条数)，单条 recall = 窗口命中数 / 期望数，聚合取均值。
 * MRR：第一条期望命中的倒数排名，未命中计 0，聚合取均值。</p>
 */
public final class EvalMetrics {

    private EvalMetrics() {
    }

    /** recall@k 聚合（k=4 门禁口径：窗口内 = 结果列表前 4 条） */
    public static double meanRecall(List<EvalCaseResult> results) {
        return mean(results, EvalCaseResult::getRecall);
    }

    /** MRR 聚合 */
    public static double meanMrr(List<EvalCaseResult> results) {
        return mean(results, EvalCaseResult::getReciprocalRank);
    }

    /** 按场景类别聚合 recall@k：category -> recall */
    public static Map<String, Double> recallByCategory(List<EvalCaseResult> results) {
        return results.stream().collect(Collectors.groupingBy(EvalCaseResult::getCategory,
                Collectors.collectingAndThen(Collectors.toList(), EvalMetrics::meanRecall)));
    }

    private static double mean(List<EvalCaseResult> results,
                               java.util.function.ToDoubleFunction<EvalCaseResult> fn) {
        if (results == null || results.isEmpty()) {
            return 0.0;
        }
        DoubleSummaryStatistics stats = results.stream().mapToDouble(fn).summaryStatistics();
        return stats.getAverage();
    }
}
