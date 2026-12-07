package com.gewu.module.evals.service;

import com.gewu.module.evals.dto.EvalCase;
import com.gewu.module.evals.dto.EvalCaseFile;
import com.gewu.module.evals.dto.EvalCaseResult;
import com.gewu.module.evals.dto.EvalExpectation;
import com.gewu.module.evals.dto.EvalReport;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.knowledge.service.KnowledgeLibraryService;
import com.gewu.module.setting.service.ModelProviderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V2.12.0 R1 T1.2/T1.3：检索质量评测 runner（进程内调 Service 层，不起容器）。
 *
 * <p>双入口之一：管理端点 POST /api/evals/run（ADMIN）。另一入口为 test-profile
 * runner（RetrievalEvalGateTest）。逐条调用 {@link KnowledgeBaseService#hybridSearch}，
 * 计算 recall@4 与 MRR；报告标注本次实际生效检索路径（向量路可用/降级——嵌入服务探针判定）；
 * 与 baseline.json 同层基线比对，recall@4 下降超过阈值判门禁失败；基线更新必须显式
 * updateBaseline=true（防顺手刷基线）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RetrievalEvalService {

    private final KnowledgeBaseService knowledgeBaseService;
    private final ModelProviderService modelProviderService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${gewu.evals.cases-dir:}")
    private String casesDirOverride;

    @Value("${gewu.evals.baseline-path:}")
    private String baselinePathOverride;

    /** 门禁阈值：recall@4 绝对下降超过该值判失败（默认 0.05） */
    @Value("${gewu.evals.recall-drop-threshold:0.05}")
    private double recallDropThreshold;

    /** 路径分层比对说明（报告透出，解释门禁防误报机制） */
    public static final String LAYERING_NOTE =
            "路径分层比对说明：门禁按本次实际生效检索路径（vector=向量路可用 / bm25-only=向量路降级）"
                    + "与 baseline.json 中同层基线条目比对，两层互不影响。向量服务可用性翻转（密钥失效、"
                    + "网络抖动等）导致本次走 bm25-only 时，只与 bm25-only 基线比对，不会误伤 vector 层基线，"
                    + "反之亦然——避免检索路径翻转被误判为检索质量回退。某层首次运行时为 NO_BASELINE（不判失败），"
                    + "经人工确认后用 updateBaseline=true 显式记录该层基线（防顺手刷基线）。";

    /**
     * 执行一次评测。
     *
     * @param updateBaseline true=把本次结果写入同层基线（显式操作，跳过门禁比对）；false=与既有基线做门禁比对
     */
    public EvalReport run(boolean updateBaseline) throws IOException {
        Path casesFile = resolveCasesFile();
        EvalCaseFile caseFile = objectMapper.readValue(casesFile.toFile(), EvalCaseFile.class);
        List<EvalCase> cases = caseFile.getCases();
        if (cases == null || cases.isEmpty()) {
            throw new IllegalStateException("评测集为空: " + casesFile);
        }

        // 路径探测：向量路可用性（嵌入服务探针）+ BM25 路（SQL 可达性）
        String vectorProbeDetail = probeVectorPath();
        boolean bm25Available = probeBm25Path();
        String pathMode = detectPathMode(vectorProbeDetail, bm25Available);

        long start = System.currentTimeMillis();
        List<EvalCaseResult> results = new ArrayList<>(cases.size());
        for (EvalCase evalCase : cases) {
            results.add(evalOne(evalCase));
        }
        long elapsed = System.currentTimeMillis() - start;

        double recallAt4 = EvalMetrics.meanRecall(results);
        double mrr = EvalMetrics.meanMrr(results);

        EvalReport report = new EvalReport();
        report.setPathMode(pathMode);
        report.setVectorPathDetail(vectorProbeDetail + "；bm25 路 " + (bm25Available ? "可用" : "不可用")
                + "；" + LAYERING_NOTE);
        report.setTimestamp(OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        report.setCaseFile(casesFile.getFileName().toString());
        report.setTotal(results.size());
        report.setRecallAt4(round4(recallAt4));
        report.setMrr(round4(mrr));
        report.setCategoryStats(categoryStats(results));
        report.setResults(results);

        BaselineStore store = new BaselineStore(resolveBaselineFile());
        if (updateBaseline) {
            if (BaselineStore.PATH_UNAVAILABLE.equals(pathMode)) {
                throw new IllegalStateException("向量路与 BM25 路均不可用，拒绝写入基线（评测环境异常）");
            }
            store.update(pathMode, results.size(), recallAt4, mrr);
            log.warn("[evals] 显式更新基线（updateBaseline=true）pathMode={} recallAt4={} mrr={}",
                    pathMode, round4(recallAt4), round4(mrr));
        } else {
            report.setBaselineComparison(compare(store, pathMode, results, recallAt4, mrr));
        }
        log.info("[evals] 评测完成 pathMode={} total={} recall@4={} mrr={} elapsedMs={} updateBaseline={}",
                pathMode, results.size(), round4(recallAt4), round4(mrr), elapsed, updateBaseline);
        return report;
    }

    /** 门禁是否通过（供端点/runner 判定退出码）；未跑门禁（写基线模式）返回 true */
    public boolean gatePassed(EvalReport report) {
        EvalReport.BaselineComparison cmp = report.getBaselineComparison();
        return cmp == null || cmp.isPassed();
    }

    /**
     * 取原始目标实例。
     *
     * <p>Spring 6.1 测试上下文中 CGLIB 代理存在「方法体在代理实例自身执行（final 字段为 null）」
     * 的异常路径（服务端运行不受影响）；评测进程内直调需拿到未代理的原始实例。
     * 非代理环境下原样返回，无副作用。</p>
     */
    private KnowledgeBaseService kb() {
        Object unwrapped = AopProxyUtils.getSingletonTarget(knowledgeBaseService);
        return unwrapped instanceof KnowledgeBaseService kbs ? kbs : knowledgeBaseService;
    }

    /** 单条用例：进程内调 hybridSearch，按「文档名 + 内容摘要前 16 位」双锚点判定命中。
     * V2.14.0 R4：检索评测固定限定评测库（语料边界精确化 + 跨库不串隔离验证） */
    private EvalCaseResult evalOne(EvalCase evalCase) {
        int topK = evalCase.getTopK() > 0 ? evalCase.getTopK() : 4;
        List<KnowledgeSearchResult> hits =
                kb().hybridSearchInLibraries(evalCase.getQuery(),
                        List.of(KnowledgeLibraryService.EVALS_LIBRARY_ID), topK, null);

        Set<String> expected = new HashSet<>();
        if (evalCase.getExpect() != null) {
            for (EvalExpectation e : evalCase.getExpect()) {
                expected.add(e.getDocName() + "#" + e.getContentDigest());
            }
        }

        int window = Math.min(4, hits.size());
        int hitCount = 0;
        int firstHitRank = 0;
        for (int i = 0; i < hits.size(); i++) {
            KnowledgeSearchResult r = hits.get(i);
            String anchor = r.getDocumentName() + "#" + EvalDigests.sha256Prefix16(r.getContent());
            if (expected.contains(anchor)) {
                if (i < window) {
                    hitCount++;
                }
                if (firstHitRank == 0) {
                    firstHitRank = i + 1;
                }
            }
        }

        EvalCaseResult result = new EvalCaseResult();
        result.setId(evalCase.getId());
        result.setCategory(evalCase.getCategory());
        result.setQuery(evalCase.getQuery());
        result.setTopK(topK);
        result.setExpectCount(expected.size());
        result.setHitCount(hitCount);
        result.setRecall(expected.isEmpty() ? 0.0 : (double) hitCount / expected.size());
        result.setReciprocalRank(firstHitRank == 0 ? 0.0 : 1.0 / firstHitRank);
        result.setFirstHitRank(firstHitRank);
        result.setTopResultDocName(hits.isEmpty() ? null : hits.get(0).getDocumentName());
        return result;
    }

    /** 门禁比对：仅与同层（pathMode）基线比；无基线不判失败（见 LAYERING_NOTE） */
    private EvalReport.BaselineComparison compare(BaselineStore store, String pathMode,
                                                  List<EvalCaseResult> results,
                                                  double recallAt4, double mrr) throws IOException {
        BaselineStore.PathBaseline baseline = store.load(pathMode);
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
        cmp.setBaselineMrr(round4(baseline.mrr()));
        cmp.setRecallDrop(round4(baseline.recallAt4() - recallAt4));
        BaselineGate.Verdict verdict = BaselineGate.evaluate(baseline.recallAt4(), recallAt4, recallDropThreshold);
        cmp.setPassed(verdict != BaselineGate.Verdict.FAIL);
        if (verdict == BaselineGate.Verdict.FAIL) {
            List<String> regressed = results.stream()
                    .filter(r -> r.getRecall() < 1.0)
                    .map(r -> r.getId() + "(recall=" + round2(r.getRecall()) + ", top1=" + r.getTopResultDocName() + ")")
                    .toList();
            cmp.setRegressedCaseIds(regressed);
            log.warn("[evals][GATE-FAIL] pathMode={} recall@4 {} -> {} (drop {} > {}), 未达标: {}",
                    pathMode, round4(baseline.recallAt4()), round4(recallAt4),
                    round4(baseline.recallAt4() - recallAt4), recallDropThreshold, regressed);
        }
        return cmp;
    }

    private Map<String, List<Double>> categoryStats(List<EvalCaseResult> results) {
        Map<String, List<Double>> stats = new LinkedHashMap<>();
        EvalMetrics.recallByCategory(results).entrySet().stream()
                .sorted(Comparator.comparing(Map.Entry::getKey))
                .forEach(e -> {
                    List<EvalCaseResult> group = results.stream()
                            .filter(r -> e.getKey().equals(r.getCategory())).toList();
                    stats.put(e.getKey(), List.of(round4(e.getValue()), round4(EvalMetrics.meanMrr(group)),
                            (double) group.size()));
                });
        return stats;
    }

    /**
     * 向量路探针：真实调嵌入服务 embed 一条探针文本（与 hybridSearch 同一模型来源）。
     * 可用返回 "vector=available"；不可用返回 "vector=degraded(<原因截断>)"。
     */
    private String probeVectorPath() {
        try {
            modelProviderService.getEmbeddingModel().embed("评测路径探针").content();
            return "vector=available";
        } catch (Exception e) {
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (reason.length() > 200) {
                reason = reason.substring(0, 200);
            }
            log.warn("[evals] 向量路探针失败（降级 bm25-only）: {}", reason);
            return "vector=degraded(" + reason + ")";
        }
    }

    private String detectPathMode(String vectorProbeDetail, boolean bm25Available) {
        boolean vectorOk = vectorProbeDetail.startsWith("vector=available");
        if (vectorOk && bm25Available) {
            return BaselineStore.PATH_VECTOR;
        }
        if (bm25Available) {
            return BaselineStore.PATH_BM25_ONLY;
        }
        return BaselineStore.PATH_UNAVAILABLE;
    }

    private boolean probeBm25Path() {
        try {
            kb().searchBm25("评测路径探针", null, 1);
            return true;
        } catch (Exception e) {
            log.warn("[evals] BM25 路探针失败: {}", e.getMessage());
            return false;
        }
    }

    private Path resolveCasesFile() {
        Path dir = EvalPaths.locate("cases", casesDirOverride);
        try (var stream = Files.list(dir)) {
            List<Path> files = stream.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
            if (files.isEmpty()) {
                throw new IllegalStateException("评测集目录无 JSON 文件: " + dir);
            }
            // V2.12.0 R4 后本目录新增 answer-golden.json（回答黄金集，AnswerEvalService 专用）；
            // 检索评测固定锁定 retrieval-cases.json，保持 P0 行为零改变（检索评测产物零改动红线）
            return files.stream()
                    .filter(p -> p.getFileName().toString().equals("retrieval-cases.json"))
                    .findFirst()
                    .orElseGet(() -> {
                        log.warn("[evals] 检索评测集 retrieval-cases.json 不存在，回退字典序第一个: {}", files.get(0));
                        return files.get(0);
                    });
        } catch (IOException e) {
            throw new IllegalStateException("读取评测集目录失败: " + dir, e);
        }
    }

    private Path resolveBaselineFile() {
        return EvalPaths.locate("baseline.json", baselinePathOverride);
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
