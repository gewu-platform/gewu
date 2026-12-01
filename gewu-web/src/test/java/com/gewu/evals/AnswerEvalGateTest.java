package com.gewu.evals;

import com.gewu.module.evals.dto.AnswerCaseResult;
import com.gewu.module.evals.dto.AnswerEvalReport;
import com.gewu.module.evals.dto.EvalReport;
import com.gewu.module.evals.service.AnswerEvalService;
import com.gewu.module.evals.service.AnswerGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.12.0 R4 T4.2：回答质量黄金基线门禁单测（纯 JUnit，无 Spring/无真实 LLM——
 * 注入固定回答 stub 生成器，黄金集文件与基线落 @TempDir）。
 *
 * <p>覆盖：NO_BASELINE 不判失败、显式写基线（updateBaseline=true）、
 * 门禁通过（召回持平）、门禁失败（回答质量回退超阈值 + regressedCaseIds 定位）、
 * 报告标注生成器模式。</p>
 */
class AnswerEvalGateTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    /** 可编程 stub：query → 固定回答（测试主链路注入 mock/stub 的形态） */
    private static class ScriptedGenerator implements AnswerGenerator {
        private final Map<String, String> script = new ConcurrentHashMap<>();

        @Override
        public String generate(String query) {
            return script.getOrDefault(query, "");
        }

        @Override
        public String mode() {
            return "scripted-stub";
        }
    }

    private Path writeGoldenFile(String... caseOverrides) throws Exception {
        StringBuilder json = new StringBuilder();
        json.append("{")
                .append("\"version\":1,\"name\":\"t\",\"cases\":[");
        json.append("""
                {"id":"c1","category":"proper-noun","query":"Q1","referenceDoc":"d.md",
                 "expectPoints":[{"point":"p1","keywords":["alpha"]},{"point":"p2","keywords":["beta"]}]},
                {"id":"c2","category":"model","query":"Q2","referenceDoc":"d.md",
                 "expectPoints":[{"point":"p1","keywords":["gamma"]},{"point":"p2","keywords":["delta"]}]}
                """);
        json.append("]}");
        Path file = tempDir.resolve("answer-golden.json");
        Files.writeString(file, json.toString());
        return file;
    }

    private AnswerEvalService newService(AnswerGenerator generator) {
        return new AnswerEvalService(generator,
                tempDir.resolve("answer-golden.json").toString(),
                tempDir.resolve("answer-golden-baseline.json").toString(), 0.05);
    }

    @Test
    void 首跑无基线_NO_BASELINE不判失败() throws Exception {
        writeGoldenFile();
        ScriptedGenerator gen = new ScriptedGenerator();
        gen.script.put("Q1", "包含 alpha 与 beta 的完整回答");
        gen.script.put("Q2", "包含 gamma 与 delta 的完整回答");
        AnswerEvalService service = newService(gen);

        AnswerEvalReport report = service.run(false);

        assertThat(report.getTotal()).isEqualTo(2);
        assertThat(report.getMeanPointRecall()).isEqualTo(1.0);
        assertThat(report.getGeneratorMode()).isEqualTo("scripted-stub");
        EvalReport.BaselineComparison cmp = report.getBaselineComparison();
        assertThat(cmp).isNotNull();
        assertThat(cmp.isPassed()).as("无基线不判失败（NO_BASELINE）").isTrue();
        assertThat(service.gatePassed(report)).isTrue();
    }

    @Test
    void 显式写基线后_质量持平门禁通过() throws Exception {
        writeGoldenFile();
        ScriptedGenerator gen = new ScriptedGenerator();
        gen.script.put("Q1", "alpha beta");
        gen.script.put("Q2", "gamma delta");
        AnswerEvalService service = newService(gen);

        // 1) 显式写基线
        AnswerEvalReport written = service.run(true);
        assertThat(written.getBaselineComparison()).as("写基线模式无比对").isNull();
        assertThat(tempDir.resolve("answer-golden-baseline.json")).exists();

        // 2) 同等质量复跑：门禁通过
        AnswerEvalReport report = service.run(false);
        assertThat(report.getMeanPointRecall()).isEqualTo(1.0);
        assertThat(report.getBaselineComparison().getBaselineRecallAt4()).isEqualTo(1.0);
        assertThat(report.getBaselineComparison().getRecallDrop()).isEqualTo(0.0);
        assertThat(report.getBaselineComparison().isPassed()).isTrue();
    }

    @Test
    void 回答质量回退超阈值_门禁失败并定位未达标用例() throws Exception {
        writeGoldenFile();
        ScriptedGenerator gen = new ScriptedGenerator();
        gen.script.put("Q1", "alpha beta");
        gen.script.put("Q2", "gamma delta");
        AnswerEvalService service = newService(gen);
        service.run(true); // 基线 1.0

        // 回退：Q2 丢失全部要点（recall 1.0 -> 0.5，drop 0.5 > 0.05）
        gen.script.put("Q2", "答非所问");
        AnswerEvalReport report = service.run(false);

        assertThat(report.getMeanPointRecall()).isEqualTo(0.5);
        EvalReport.BaselineComparison cmp = report.getBaselineComparison();
        assertThat(cmp.isPassed()).as("recall 下降 0.5 > 0.05 应判失败").isFalse();
        assertThat(cmp.getRegressedCaseIds()).isNotEmpty();
        assertThat(cmp.getRegressedCaseIds().get(0)).contains("c2");
        assertThat(service.gatePassed(report)).isFalse();
        // 未命中要点明细可定位
        AnswerCaseResult c2 = report.getResults().stream()
                .filter(r -> r.getId().equals("c2")).findFirst().orElseThrow();
        assertThat(c2.getHitPoints()).isZero();
        assertThat(c2.getMissedPoints()).containsExactly("p1", "p2");
    }
}
