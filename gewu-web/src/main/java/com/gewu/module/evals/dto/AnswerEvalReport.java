package com.gewu.module.evals.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * V2.12.0 R4 T4.2：回答质量评测报告。
 *
 * <p>门禁指标：meanPointRecall（全集平均要点召回），与 answer-golden-baseline.json
 * 的 {@code answer} 层基线比对，阈值规则同检索门禁（绝对下降 > 5% 判失败，
 * 复用 {@link EvalReport.BaselineComparison} 与 {@link com.gewu.module.evals.service.BaselineGate}）。</p>
 */
@Data
public class AnswerEvalReport {

    /** 回答生成器模式标注：llm（真实回答链路）/ stub-retrieval-echo（测试 stub）/ 自定义 */
    private String generatorMode;

    /** 本次运行时间戳（ISO-8601） */
    private String timestamp;

    /** 黄金集文件名 */
    private String caseFile;

    /** 用例总数 */
    private int total;

    /** 全集平均要点召回（门禁指标，0-1） */
    private double meanPointRecall;

    /** 门禁阈值（透出） */
    private double threshold;

    /** V2.13.0 R1/T2：绝对水位阈值（meanPointRecall 最低要求，与相对降幅门禁双轨） */
    private double absoluteFloor;

    /** V2.13.0 R1/T2：绝对水位判定结果；null=写基线模式未判定 */
    private Boolean absolutePassed;

    /** V2.13.0 R3：评审模式标注（llm-judge / 未启用时为 null） */
    private String judgeMode;

    /** V2.13.0 R3：全集平均忠实度（0-1）；null=评审降级未产出任何有效分 */
    private Double meanFaithfulness;

    /** V2.13.0 R3：全集平均答切题度（0-1）；null=评审降级未产出任何有效分 */
    private Double meanRelevance;

    /** V2.13.0 R3：评审降级条数（解析失败/调用异常/语境不可得；降级不影响门禁） */
    private int judgeDegradedCount;

    /** V2.13.0 收尾 #3：refusal 类词法反幻觉信号触发条数（疑似编造，仅标记） */
    private int hallucinationSignalCount;

    /** V2.13.0 收尾 #6：多跑方差报告（runs>1 时透出；null=单跑） */
    private List<Double> runRecalls;
    private Double recallStdDev;

    /** 分场景平均要点召回：category -> recall */
    private Map<String, Double> categoryStats;

    /** 基线比对结果；写基线模式为 null */
    private EvalReport.BaselineComparison baselineComparison;

    /** 单条结果 */
    private List<AnswerCaseResult> results;
}
