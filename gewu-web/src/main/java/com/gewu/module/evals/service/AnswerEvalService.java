package com.gewu.module.evals.service;

import com.gewu.module.evals.dto.AnswerCaseFile;
import com.gewu.module.evals.dto.AnswerCaseResult;
import com.gewu.module.evals.dto.AnswerEvalReport;
import com.gewu.module.evals.dto.AnswerGoldenCase;
import com.gewu.module.evals.dto.EvalReport;
import com.gewu.module.evals.dto.ModelCompareReport;
import com.gewu.module.knowledge.service.KnowledgeLibraryService;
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
import java.util.OptionalDouble;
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

    /** V2.13.0 收尾 #6：多跑方差（每条 case 生成 N 次取均值；1=单跑，>1 时 token 成本线性增加） */
    @Value("${gewu.evals.answer-runs:1}")
    private int answerRuns = 1;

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

        // V2.13.0 收尾 #6：多跑方差——runs>1 时对同一黄金集重复跑批（每次独立生成），
        // 报告透出各跑 meanRecall 序列与标准差（量化评测本身的不确定性）
        List<Double> runRecalls = new ArrayList<>();
        runRecalls.add(meanRecall(results));
        if (answerRuns > 1) {
            for (int run = 1; run < answerRuns; run++) {
                List<AnswerCaseResult> rerun = new ArrayList<>(cases.size());
                for (AnswerGoldenCase goldenCase : cases) {
                    rerun.add(evalOne(goldenCase));
                }
                runRecalls.add(meanRecall(rerun));
            }
            log.info("[evals][answer] 多跑方差：runs={} recalls={}", answerRuns, runRecalls);
        }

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

        // V2.13.0 收尾 #6：方差透出（单跑 stdDev=0）
        report.setRunRecalls(runRecalls.stream().map(r -> round4(r)).toList());
        if (runRecalls.size() > 1) {
            double avg = runRecalls.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
            double variance = runRecalls.stream().mapToDouble(r -> (r - avg) * (r - avg)).sum() / runRecalls.size();
            report.setRecallStdDev(round4(Math.sqrt(variance)));
        } else {
            report.setRecallStdDev(0.0);
        }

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

        // V2.13.0 收尾 #3：refusal 类词法反幻觉信号聚合计数
        report.setHallucinationSignalCount((int) results.stream()
                .filter(r -> Boolean.TRUE.equals(r.getHallucinationSignal())).count());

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

    /** 单条用例：生成回答 → 规则要点匹配计分（要点级 recall）→ 评审双指标 → 成本透出 */
    private AnswerCaseResult evalOne(AnswerGoldenCase goldenCase) {
        String answer;
        Integer promptTokens = null;
        Integer completionTokens = null;
        Long latencyMs = null;
        try {
            // V2.13.0 收尾 #8：带成本/延迟指标的生成（LLM 链路透出 token，stub 链路仅延迟）
            AnswerGenerator.GenerationMetrics metrics = answerGenerator.generateWithMetrics(goldenCase.getQuery());
            answer = metrics.getAnswer();
            promptTokens = metrics.getPromptTokens();
            completionTokens = metrics.getCompletionTokens();
            latencyMs = metrics.getLatencyMs();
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
        // V2.13.0 收尾 #8：成本/延迟同屏
        result.setLatencyMs(latencyMs);
        result.setPromptTokens(promptTokens);
        result.setCompletionTokens(completionTokens);
        // V2.13.0 收尾 #3：refusal 类词法反幻觉信号——拒答型回答中出现具体事实模式即标记
        // （确定性词法层，与 judge 语义评审互补；仅标记不改门禁）
        if ("refusal".equals(goldenCase.getCategory()) && answer != null && !answer.isBlank()) {
            result.setHallucinationSignal(AnswerPointMatcher.containsConcreteFactPattern(answer));
        }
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

    // ==================== V2.13.0 收尾 #7：模型 A/B 对比 ====================

    /**
     * 两模型同黄金集对比：逐 case 各生成一次（temperature 0 覆写链）→ 要点召回对比 →
     * LLM judge pairwise 择优（PREFER A/B/TIE）。输出胜率与逐 case 明细。
     * 生成侧经 {@link AgentService#chatSimple} 直调（不走 answerGenerator，
     * 因其绑定激活模型；对比需显式 modelId）。
     */
    public ModelCompareReport compareModels(String modelA, String modelB,
                                            com.gewu.module.agent.service.AgentService agentService,
                                            com.gewu.module.knowledge.service.KnowledgeBaseService knowledgeBaseService,
                                            com.gewu.module.evals.service.LlmJudgeService judge) throws IOException {
        Path casesFile = resolveCasesFile();
        AnswerCaseFile caseFile = objectMapper.readValue(casesFile.toFile(), AnswerCaseFile.class);
        List<AnswerGoldenCase> cases = caseFile.getCases();
        if (cases == null || cases.isEmpty()) {
            throw new IllegalStateException("回答黄金集为空: " + casesFile);
        }

        ModelCompareReport report = new ModelCompareReport();
        report.setModelA(modelA);
        report.setModelB(modelB);
        report.setTotal(cases.size());
        List<ModelCompareReport.CompareCaseResult> rows = new ArrayList<>(cases.size());
        int winsA = 0, winsB = 0, ties = 0, degraded = 0;
        double sumRecallA = 0, sumRecallB = 0;

        for (AnswerGoldenCase c : cases) {
            ModelCompareReport.CompareCaseResult row = new ModelCompareReport.CompareCaseResult();
            row.setId(c.getId());
            row.setQuery(c.getQuery());

            String context;
            try {
                // V2.14.0 R4：评测语境固定限定评测库（语料与用户文档物理分库）
                context = knowledgeBaseService.hybridSearchInLibraries(
                        c.getQuery(), List.of(KnowledgeLibraryService.EVALS_LIBRARY_ID), 4, null).stream()
                        .map(r -> "《" + r.getDocumentName() + "》：" + r.getContent())
                        .collect(java.util.stream.Collectors.joining("\n\n"));
            } catch (Exception e) {
                context = "";
            }
            String system = "你是格物平台的评测回答器。请仅依据以下知识库资料回答用户问题，"
                    + "用事实性陈述完整覆盖问题涉及的要点，不要编造资料未提及的内容。"
                    + (context.isBlank() ? "" : "\n\n【知识库资料】\n" + context);

            String answerA = safeChat(agentService, c.getQuery(), system, modelA);
            String answerB = safeChat(agentService, c.getQuery(), system, modelB);
            double recallA = pointRecallOf(c, answerA);
            double recallB = pointRecallOf(c, answerB);
            row.setRecallA(round4(recallA));
            row.setRecallB(round4(recallB));
            sumRecallA += recallA;
            sumRecallB += recallB;

            if (judge != null) {
                OptionalDouble pref = judge.prefer(c.getQuery(), answerA, answerB);
                if (pref.isEmpty()) {
                    degraded++;
                    row.setPreference("TIE");
                    ties++;
                } else {
                    String pick = pref.getAsDouble() > 0 ? "A" : pref.getAsDouble() < 0 ? "B" : "TIE";
                    row.setPreference(pick);
                    if ("A".equals(pick)) winsA++;
                    else if ("B".equals(pick)) winsB++;
                    else ties++;
                }
            } else {
                degraded++;
                row.setPreference("TIE");
                ties++;
            }
            rows.add(row);
        }

        report.setWinsA(winsA);
        report.setWinsB(winsB);
        report.setTies(ties);
        report.setJudgeDegradedCount(degraded);
        report.setMeanRecallA(round4(sumRecallA / Math.max(1, cases.size())));
        report.setMeanRecallB(round4(sumRecallB / Math.max(1, cases.size())));
        report.setResults(rows);
        log.info("[evals][compare] A={} B={} total={} winsA={} winsB={} ties={} meanRecallA={} meanRecallB={}",
                modelA, modelB, cases.size(), winsA, winsB, ties,
                report.getMeanRecallA(), report.getMeanRecallB());
        return report;
    }

    private String safeChat(com.gewu.module.agent.service.AgentService agentService,
                            String query, String system, String modelId) {
        try {
            com.gewu.module.agent.service.AgentService.AgentResult r = agentService.chatSimple(query, system, modelId, null, 0.0);
            return r == null || r.getFinalAnswer() == null ? "" : r.getFinalAnswer();
        } catch (Exception e) {
            log.warn("[evals][compare] 生成失败 model={} err={}", modelId, e.getMessage());
            return "";
        }
    }

    private double pointRecallOf(AnswerGoldenCase c, String answer) {
        int total = c.getExpectPoints() == null ? 0 : c.getExpectPoints().size();
        if (total == 0) return 0.0;
        int hit = 0;
        for (AnswerGoldenCase.AnswerExpectPoint p : c.getExpectPoints()) {
            if (AnswerPointMatcher.isPointHit(p.getKeywords(), answer)) hit++;
        }
        return (double) hit / total;
    }
}
