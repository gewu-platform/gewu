package com.gewu.evals;

import com.gewu.module.evals.service.BaselineGate;
import com.gewu.module.evals.service.BaselineStore;
import com.gewu.module.evals.service.EvalDigests;
import com.gewu.module.evals.service.EvalMetrics;
import com.gewu.module.evals.dto.EvalCaseResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.12.0 R1 T1.2/T1.3：评测计算核心单测——recall/MRR 计算、基线比对门禁、路径分层基线存取。
 * 纯 JUnit，无 Spring 上下文。
 */
class EvalMetricsAndGateTest {

    private static EvalCaseResult result(String id, String category, double recall, double rr) {
        EvalCaseResult r = new EvalCaseResult();
        r.setId(id);
        r.setCategory(category);
        r.setRecall(recall);
        r.setReciprocalRank(rr);
        return r;
    }

    // ==================== recall / MRR 计算 ====================

    @Test
    void recallAt4与MRR按均值聚合() {
        List<EvalCaseResult> results = List.of(
                result("c1", "proper-noun", 1.0, 1.0),   // 第 1 位命中
                result("c2", "proper-noun", 1.0, 0.5),   // 第 2 位命中
                result("c3", "code", 0.0, 0.0),          // 未命中
                result("c4", "code", 0.5, 0.25));        // 2 期望命中 1

        assertThat(EvalMetrics.meanRecall(results)).isEqualTo(0.625);
        assertThat(EvalMetrics.meanMrr(results)).isEqualTo(0.4375);
        Map<String, Double> byCategory = EvalMetrics.recallByCategory(results);
        assertThat(byCategory).containsEntry("proper-noun", 1.0).containsEntry("code", 0.25);
    }

    @Test
    void 空结果集与全零结果不产生NaN() {
        assertThat(EvalMetrics.meanRecall(List.of())).isZero();
        assertThat(EvalMetrics.meanMrr(List.of())).isZero();
        assertThat(EvalMetrics.meanRecall(List.of(result("c1", "code", 0.0, 0.0)))).isZero();
    }

    // ==================== 内容摘要锚定 ====================

    @Test
    void 内容摘要为SHA256前16位且稳定() {
        String d1 = EvalDigests.sha256Prefix16("格物平台");
        assertThat(d1).hasSize(16).matches("[0-9a-f]{16}");
        // 空串摘要 = SHA-256("") 前 16 位
        assertThat(EvalDigests.sha256Prefix16("")).isEqualTo("e3b0c44298fc1c14");
        // 同内容稳定、不同内容不同
        assertThat(EvalDigests.sha256Prefix16("格物平台")).isEqualTo(d1);
        assertThat(EvalDigests.sha256Prefix16("格物平台 ")).isNotEqualTo(d1);
        assertThat(EvalDigests.sha256Prefix16(null)).isEqualTo(EvalDigests.sha256Prefix16(""));
    }

    // ==================== 门禁阈值判定 ====================

    @Test
    void 门禁阈值恰好等于5个点不判失败_超过才失败() {
        // 下降正好 0.05：通过（阈值语义为「下降 > 5%」）
        assertThat(BaselineGate.evaluate(0.90, 0.85, 0.05)).isEqualTo(BaselineGate.Verdict.PASS);
        // 下降 0.050001：失败（40 条集上即「丢超过 2 条」）
        assertThat(BaselineGate.evaluate(0.90, 0.849999, 0.05)).isEqualTo(BaselineGate.Verdict.FAIL);
        // 提升：通过
        assertThat(BaselineGate.evaluate(0.80, 0.95, 0.05)).isEqualTo(BaselineGate.Verdict.PASS);
        // 持平：通过
        assertThat(BaselineGate.evaluate(0.80, 0.80, 0.05)).isEqualTo(BaselineGate.Verdict.PASS);
    }

    @Test
    void 无基线时门禁返回NO_BASELINE不判失败() {
        assertThat(BaselineGate.evaluate(null, 0.0, 0.05)).isEqualTo(BaselineGate.Verdict.NO_BASELINE);
    }

    // ==================== 路径分层基线存取 ====================

    @TempDir
    Path tempDir;

    @Test
    void 基线按路径分层存储且更新互不覆盖() throws Exception {
        Path file = tempDir.resolve("baseline.json");
        BaselineStore store = new BaselineStore(file);

        // 首次：两层都无基线
        assertThat(store.load(BaselineStore.PATH_VECTOR)).isNull();
        assertThat(store.load(BaselineStore.PATH_BM25_ONLY)).isNull();

        // 记录 vector 层基线 → bm25-only 层仍无基线（向量路翻转不误报的前提）
        store.update(BaselineStore.PATH_VECTOR, 72, 0.95, 0.88);
        assertThat(store.load(BaselineStore.PATH_VECTOR).recallAt4()).isEqualTo(0.95);
        assertThat(store.load(BaselineStore.PATH_VECTOR).totalCases()).isEqualTo(72);
        assertThat(store.load(BaselineStore.PATH_BM25_ONLY)).isNull();

        // 再记录 bm25-only 层 → vector 层保留
        store.update(BaselineStore.PATH_BM25_ONLY, 72, 0.80, 0.70);
        assertThat(store.load(BaselineStore.PATH_VECTOR).recallAt4()).isEqualTo(0.95);
        assertThat(store.load(BaselineStore.PATH_BM25_ONLY).recallAt4()).isEqualTo(0.80);
        assertThat(store.load(BaselineStore.PATH_BM25_ONLY).mrr()).isEqualTo(0.70);

        // 覆盖同层 → 只动本层
        store.update(BaselineStore.PATH_VECTOR, 72, 0.97, 0.90);
        assertThat(store.load(BaselineStore.PATH_VECTOR).recallAt4()).isEqualTo(0.97);
        assertThat(store.load(BaselineStore.PATH_BM25_ONLY).recallAt4()).isEqualTo(0.80);
        assertThat(store.loadAll()).containsOnlyKeys(BaselineStore.PATH_VECTOR, BaselineStore.PATH_BM25_ONLY);
    }
}
