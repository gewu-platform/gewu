package com.gewu.evals;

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
 * V2.13.0 R1/T2：绝对水位门禁双轨单测（纯 JUnit，stub 生成器 + @TempDir）。
 *
 * <p>覆盖：无基线时绝对水位仍生效（消除"无基线=不判"漏洞）/
 * 绝对水位不达标 gatePassed=false / 达标通过 / floor=0 关闭 /
 * 写基线模式同样判定绝对水位 / 报告透出 absoluteFloor 与 absolutePassed。</p>
 */
class AnswerAbsoluteFloorGateTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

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

    private Path writeGoldenFile() throws Exception {
        StringBuilder json = new StringBuilder();
        json.append("{")
                .append("\"version\":1,\"name\":\"t\",\"cases\":[");
        json.append("""
                {"id":"c1","category":"proper-noun","query":"Q1","referenceDoc":"d.md",
                 "expectPoints":[{"point":"p1","keywords":["alpha"]},{"point":"p2","keywords":["beta"]}]}
                """);
        json.append("]}");
        Path file = tempDir.resolve("answer-golden.json");
        Files.writeString(file, json.toString());
        return file;
    }

    private AnswerEvalService newService(AnswerGenerator generator, double absoluteFloor) {
        return new AnswerEvalService(generator,
                tempDir.resolve("answer-golden.json").toString(),
                tempDir.resolve("answer-golden-baseline.json").toString(), 0.05, absoluteFloor);
    }

    @Test
    void 无基线时绝对水位不达标_门禁失败() throws Exception {
        writeGoldenFile();
        ScriptedGenerator gen = new ScriptedGenerator();
        gen.script.put("Q1", "答非所问"); // recall 0.0 < floor 0.7
        AnswerEvalService service = newService(gen, 0.7);

        AnswerEvalReport report = service.run(false);

        assertThat(report.getMeanPointRecall()).isEqualTo(0.0);
        assertThat(report.getAbsoluteFloor()).isEqualTo(0.7);
        assertThat(report.getAbsolutePassed()).isFalse();
        // 相对基线无（NO_BASELINE），但绝对水位不过 → 整体 fail
        assertThat(report.getBaselineComparison().isPassed()).isTrue();
        assertThat(service.gatePassed(report)).isFalse();
    }

    @Test
    void 无基线时绝对水位达标_门禁通过() throws Exception {
        writeGoldenFile();
        ScriptedGenerator gen = new ScriptedGenerator();
        gen.script.put("Q1", "包含 alpha 与 beta");
        AnswerEvalService service = newService(gen, 0.7);

        AnswerEvalReport report = service.run(false);

        assertThat(report.getAbsolutePassed()).isTrue();
        assertThat(service.gatePassed(report)).isTrue();
    }

    @Test
    void 写基线模式同样判定绝对水位() throws Exception {
        writeGoldenFile();
        ScriptedGenerator gen = new ScriptedGenerator();
        gen.script.put("Q1", "答非所问");
        AnswerEvalService service = newService(gen, 0.7);

        // updateBaseline=true：无相对基线比对，但绝对水位仍判定（写基线不豁免）
        AnswerEvalReport report = service.run(true);

        assertThat(report.getBaselineComparison()).isNull();
        assertThat(report.getAbsolutePassed()).isFalse();
        assertThat(service.gatePassed(report)).isFalse();
    }

    @Test
    void floor为0_绝对水位关闭_回到纯相对门禁() throws Exception {
        writeGoldenFile();
        ScriptedGenerator gen = new ScriptedGenerator();
        gen.script.put("Q1", "答非所问");
        AnswerEvalService service = newService(gen, 0.0);

        AnswerEvalReport report = service.run(false);

        assertThat(report.getAbsolutePassed()).isNull();
        assertThat(service.gatePassed(report)).isTrue(); // NO_BASELINE 且无绝对水位
    }
}
