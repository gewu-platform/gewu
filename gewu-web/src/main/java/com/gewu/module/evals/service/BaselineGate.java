package com.gewu.module.evals.service;

/**
 * V2.12.0 R1 T1.3：门禁判定（纯函数，可单测）。
 *
 * <p>阈值规则：recall@4 相对同层基线绝对下降 > 5%（40 条集上即 2 条量级）判失败；
 * 恰好等于 5% 不判失败（>）。无基线/路径层翻转不算失败——按「路径分层比对说明」引导补录基线。</p>
 */
public final class BaselineGate {

    /** 默认阈值：recall@4 最大允许绝对下降 */
    public static final double DEFAULT_RECALL_DROP_THRESHOLD = 0.05;

    public enum Verdict { PASS, FAIL, NO_BASELINE }

    private BaselineGate() {
    }

    /**
     * 门禁判定。
     *
     * @param baselineRecallAt4 同层基线 recall@4（null 表示无基线）
     * @param currentRecallAt4  本次 recall@4
     * @param threshold         最大允许绝对下降（> 才判失败）
     */
    public static Verdict evaluate(Double baselineRecallAt4, double currentRecallAt4, double threshold) {
        if (baselineRecallAt4 == null) {
            return Verdict.NO_BASELINE;
        }
        double drop = baselineRecallAt4 - currentRecallAt4;
        // 1e-9 容差：避免浮点误差把「恰好等于阈值」误判为超过（如 0.90-0.85 > 0.05 的二进制浮点伪差）
        return drop > threshold + 1e-9 ? Verdict.FAIL : Verdict.PASS;
    }
}
