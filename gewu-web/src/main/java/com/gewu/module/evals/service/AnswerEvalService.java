package com.gewu.module.evals.service;

import com.gewu.module.evals.dto.AnswerCaseFile;
import com.gewu.module.evals.dto.AnswerCaseResult;
import com.gewu.module.evals.dto.AnswerEvalReport;
import com.gewu.module.evals.dto.AnswerGoldenCase;
import com.gewu.module.evals.dto.EvalReport;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * V2.12.0 R4 T4.2：回答质量评测 runner（RetrievalEvalService 旁新增，检索评测产物零改动）。
 *
 * <p>链路：读黄金集（answer-golden.json）→ 逐条走 {@link AnswerGenerator}
 * （默认真实回答链路 LlmAnswerGenerator；测试/单测注入 stub）→
 * {@link AnswerPointMatcher} 规则要点匹配计分（要点级 recall）→
 * 与 answer-golden-baseline.json 的 {@code answer} 层基线比对（阈值规则同检索门禁：
 * meanPointRecall 绝对下降 > 5% 判失败；无基线不判失败，NO_BASELINE 引导人工补录）。</p>
 *
 * <p>LLM-as-judge：仅预留 {@link AnswerJudge} 接口，本版不实现（V2.12.0-PLAN R4 取舍）。</p>
 */
@Slf4j
@Service
public class AnswerEvalService {

    /** 基线层键：answer-golden-baseline.json paths.answer（与检索门禁文件分层同构，不同文件互不干扰） */
    public static final String BASELINE_LAYER_ANSWER = "answer";

    public static final String GATE_NOTE =
            "回答质量门禁说明：门禁指标为全集平均要点召回 meanPointRecall，与 answer-golden-baseline.json "
                    + "的 answer 层基线比对，绝对下降超过阈值判失败（阈值规则同检索门禁）。某层首次运行时为 "
                    + "NO_BASELINE（不判失败），经人工确认后用 updateBaseline=true 显式记录该层基线（防顺手刷基线）。";

    private final AnswerGenerator answerGenerator;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** V2.13.0 R3：LLM-as-judge（条件 Bean，开关关闭或单测手动构造时为 null → 评审跳过） */
    @Autowired(required = false)
    private LlmJudgeService judgeService;

    @Value("${gewu.evals.answer-cases-path:}")
    private String answerCasesPathOverride = "";

    @Value("${gewu.evals.answer-baseline-path:}")
    private String answerBaselinePathOverride = "";

    /** 门禁阈值：meanPointRecall 绝对下降超过该值判失败（默认 0.05，同检索门禁） */
    @Value("${gewu.evals.recall-drop-threshold:0.05}")
    private double recallDropThreshold = 0.05;

    /** V2.13.0 R1/T2：绝对水位阈值（meanPointRecall 最低要求；0=关闭。无基线时也生效，消除"无基线=不判"漏洞） */
    @Value("${gewu.evals.absolute-floor:0.7}")
    private double absoluteFloor = 0.7;

    @Autowired
    public AnswerEvalService(AnswerGenerator answerGenerator) {
        this.answerGenerator = answerGenerator;
    }

    /** 测试入口：路径覆盖与阈值可直连注入（绕过 Spring @Value，纯单测用） */
    public AnswerEvalService(AnswerGenerator answerGenerator, String casesPathOverride,
                             String baselinePathOverride, double threshold) {
        this.answerGenerator = answerGenerator;
        this.answerCasesPathOverride = casesPathOverride == null ? "" : casesPathOverride;
        this.answerBaselinePathOverride = baselinePathOverride == null ? "" : baselinePathOverride;
        this.recallDropThreshold = threshold;
    }

    /** V2.13.0 R1/T2 测试入口：额外注入绝对水位阈值（0=关闭绝对水位门禁） */
    public AnswerEvalService(AnswerGenerator answerGenerator, String casesPathOverride,
                             String baselinePathOverride, double threshold, double absoluteFloor) {
        this(answerGenerator, casesPathOverride, baselinePathOverride, threshold);
        this.absoluteFloor = absoluteFloor;
    }

    /**
     * 执行一次回答质量评测。
     *
     * @param updateBaseline true=把本次结果写入 answer 层基线（显式操作，跳过门禁比对）；false=与既有基线门禁比对
     */
    public AnswerEvalReport run(boolean updateBaseline) throws IOException {
        Path casesFile = resolveCasesFile();
        AnswerCaseFile caseFile = objectMapper.readValue(casesFile.toFile(), AnswerCaseFile.class);
        List<AnswerGoldenCase> cases = caseFile.getCases();
        if (cases == null || cases.isEmpty()) {
            throw new IllegalStateException("回答黄金集为空: " + casesFile);
        }

        long start = System.currentTimeMillis();
        List<AnswerCaseResult> results = new ArrayList<>(cases.size());
        for (AnswerGoldenCase goldenCase : cases) {
            results.add(evalOne(goldenCase));
        }
        long elapsed = System.currentTimeMillis() - start;

        double meanRecall = meanRecall(results);

        AnswerEvalReport report = new AnswerEvalReport();
        report.setGeneratorMode(answerGenerator.mode());
        report.setTimestamp(OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        report.setCaseFile(casesFile.getFileName().toString());
        report.setTotal(results.size());
        report.setMeanPointRecall(round4(meanRecall));
        report.setThreshold(recallDropThreshold);
        report.setAbsoluteFloor(absoluteFloor);
        report.setCategoryStats(categoryStats(results));
        report.setResults(results);

        // V2.13.0 R3：judge 聚合（仅统计有效分；全降级时字段留 null + 降级计数透出）
        if (judgeService != null) {
            report.setJudgeMode(judgeService.mode());
            List<Double> faith = results.stream().map(AnswerCaseResult::getFaithfulness)
                    .filter(java.util.Objects::nonNull).toList();
            List<Double> rel = results.stream().map(AnswerCaseResult::getRelevance)
                    .filter(java.util.Objects::nonNull).toList();
            report.setMeanFaithfulness(faith.isEmpty() ? null
                    : round4(faith.stream().mapToDouble(Double::doubleValue).average().orElse(0.0)));
            report.setMeanRelevance(rel.isEmpty() ? null
                    : round4(rel.stream().mapToDouble(Double::doubleValue).average().orElse(0.0)));
            report.setJudgeDegradedCount((int) results.stream()
                    .filter(r -> r.getFaithfulness() == null || r.getRelevance() == null).count());
            if (report.getJudgeDegradedCount() > 0) {
                log.warn("[evals][answer] judge 降级 {}/{} 条（解析失败/调用异常/语境不可得），不影响门禁",
                        report.getJudgeDegradedCount(), results.size());
            }
        }

        BaselineStore store = new BaselineStore(resolveBaselineFile());
        if (updateBaseline) {
            store.update(BASELINE_LAYER_ANSWER, results.size(), meanRecall, 0.0);
            log.warn("[evals][answer] 显式更新基线（updateBaseline=true）meanPointRecall={} total={}",
                    round4(meanRecall), results.size());
        } else {
            report.setBaselineComparison(compare(store, results, meanRecall));
        }
        // V2.13.0 R1/T2：绝对水位门禁双轨——写基线模式也判定（写基线不豁免绝对水位）
        if (absoluteFloor > 0) {
            report.setAbsolutePassed(meanRecall >= absoluteFloor);
            if (!report.getAbsolutePassed()) {
                log.warn("[evals][answer][GATE-FAIL] 绝对水位不达标：meanPointRecall={} < floor={}",
                        round4(meanRecall), absoluteFloor);
            }
        }
        log.info("[evals][answer] 评测完成 mode={} total={} meanPointRecall={} elapsedMs={} updateBaseline={}",
                answerGenerator.mode(), results.size(), round4(meanRecall), elapsed, updateBaseline);
        return report;
    }

    /** 门禁是否通过（供端点/runner 判定退出码）；V2.13.0 双轨：相对基线与绝对水位任一不过即 fail */
    public boolean gatePassed(AnswerEvalReport report) {
        if (report.getAbsolutePassed() != null && !report.getAbsolutePassed()) {
            return false;
        }
        EvalReport.BaselineComparison cmp = report.getBaselineComparison();
        return cmp == null || cmp.isPassed();
    }

    /** 单条用例：生成回答 → 规则要点匹配计分（要点级 recall） */
    private AnswerCaseResult evalOne(AnswerGoldenCase goldenCase) {
        String answer;
        try {
            answer = answerGenerator.generate(goldenCase.getQuery());
        } catch (Exception e) {
            log.warn("[evals][answer] 用例回答生成异常（按空回答计分）：id={}, err={}",
                    goldenCase.getId(), e.getMessage());
            answer = "";
        }

        int totalPoints = goldenCase.getExpectPoints() == null ? 0 : goldenCase.getExpectPoints().size();
        int hitPoints = 0;
        List<String> missed = new ArrayList<>();
        if (goldenCase.getExpectPoints() != null) {
            for (AnswerGoldenCase.AnswerExpectPoint point : goldenCase.getExpectPoints()) {
                boolean hit = AnswerPointMatcher.isPointHit(point.getKeywords(), answer);
                if (hit) {
                    hitPoints++;
                } else {
                    missed.add(point.getPoint());
                }
            }
        }

        AnswerCaseResult result = new AnswerCaseResult();
        result.setId(goldenCase.getId());
        result.setCategory(goldenCase.getCategory());
        result.setQuery(goldenCase.getQuery());
        result.setTotalPoints(totalPoints);
        result.setHitPoints(hitPoints);
        result.setRecall(totalPoints == 0 ? 0.0 : round4((double) hitPoints / totalPoints));
        result.setMissedPoints(missed);
        result.setAnswerPreview(answer == null ? null
                : (answer.length() > 200 ? answer.substring(0, 200) + "…" : answer));
        // V2.13.0 R3：LLM-as-judge 双指标（降级/未启用时字段留 null，不影响门禁）
        if (judgeService != null && answer != null && !answer.isBlank()) {
            judgeService.faithfulness(goldenCase.getQuery(), answer)
                    .ifPresent(v -> result.setFaithfulness(round4(v)));
            judgeService.relevance(goldenCase.getQuery(), answer)
                    .ifPresent(v -> result.setRelevance(round4(v)));
        }
        return result;
    }

    /** 门禁比对：meanPointRecall 绝对下降 > 阈值判失败；无基线不判失败（见 GATE_NOTE） */
    private EvalReport.BaselineComparison compare(BaselineStore store, List<AnswerCaseResult> results,
                                                  double meanRecall) throws IOException {
        BaselineStore.PathBaseline baseline = store.load(BASELINE_LAYER_ANSWER);
        EvalReport.BaselineComparison cmp = new EvalReport.BaselineComparison();
        cmp.setThreshold(recallDropThreshold);
        if (baseline == null) {
            cmp.setPassed(true); // NO_BASELINE：门禁不判失败，报告引导补录
            cmp.setBaselineRecallAt4(Double.NaN);
            cmp.setBaselineMrr(Double.NaN);
            cmp.setRecallDrop(Double.NaN);
            return cmp;
        }
        cmp.setBaselineTimestamp(baseline.recordedAt());
        cmp.setBaselineRecallAt4(round4(baseline.recallAt4()));
        cmp.setBaselineMrr(Double.NaN); // 回答门禁无 MRR 维度，字段占位保持比对结构同构
        cmp.setRecallDrop(round4(baseline.recallAt4() - meanRecall));
        BaselineGate.Verdict verdict = BaselineGate.evaluate(baseline.recallAt4(), meanRecall, recallDropThreshold);
        cmp.setPassed(verdict != BaselineGate.Verdict.FAIL);
        if (verdict == BaselineGate.Verdict.FAIL) {
            List<String> regressed = results.stream()
                    .filter(r -> r.getRecall() < 1.0)
                    .map(r -> r.getId() + "(recall=" + round2(r.getRecall()) + ", missed="
                            + (r.getMissedPoints() == null ? 0 : r.getMissedPoints().size()) + ")")
                    .toList();
            cmp.setRegressedCaseIds(regressed);
            log.warn("[evals][answer][GATE-FAIL] meanPointRecall {} -> {} (drop {} > {}), 未达标: {}",
                    round4(baseline.recallAt4()), round4(meanRecall),
                    round4(baseline.recallAt4() - meanRecall), recallDropThreshold, regressed);
        }
        return cmp;
    }

    private double meanRecall(List<AnswerCaseResult> results) {
        return results.stream().mapToDouble(AnswerCaseResult::getRecall).average().orElse(0.0);
    }

    private Map<String, Double> categoryStats(List<AnswerCaseResult> results) {
        return results.stream().collect(Collectors.groupingBy(AnswerCaseResult::getCategory,
                LinkedHashMap::new,
                Collectors.collectingAndThen(Collectors.toList(),
                        list -> round4(list.stream().mapToDouble(AnswerCaseResult::getRecall)
                                .average().orElse(0.0)))));
    }

    private Path resolveCasesFile() {
        if (answerCasesPathOverride != null && !answerCasesPathOverride.isBlank()) {
            return Path.of(answerCasesPathOverride);
        }
        Path dir = EvalPaths.locate("cases", null);
        Path file = dir.resolve("answer-golden.json");
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException("回答黄金集不存在: " + file);
        }
        return file;
    }

    private Path resolveBaselineFile() {
        if (answerBaselinePathOverride != null && !answerBaselinePathOverride.isBlank()) {
            return Path.of(answerBaselinePathOverride);
        }
        return EvalPaths.locate("answer-golden-baseline.json", null);
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
