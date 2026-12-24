package com.gewu.evals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.12.0 R4 T4.1：回答黄金集守卫（纯 JUnit，无 Spring/无 LLM）。
 *
 * <p>保证四件事：</p>
 * <ol>
 *   <li>标注格式完整：id 唯一 / query 非空 / 每条 expectPoints 非空 /
 *       每要点 point 与 keywords 非空；</li>
 *   <li>期望要点可推导性：每要点至少一个 keyword 是 referenceDoc 语料原文子串
 *       （归一化后，与 AnswerPointMatcher 同源）——要点不从语料推导即在此处失败；</li>
 *   <li>规模与覆盖：≥ 20 条、四类场景齐备（复用 P0 语料四类场景）；</li>
 *   <li>语料仍满足单 chunk 约束（R1 语料硬约束不被 R4 破坏）。</li>
 * </ol>
 */
class AnswerGoldenConsistencyTest {

    private static final Path EVALS_DIR = locateEvalsDir();
    private static final Path CORPUS_DIR = EVALS_DIR.resolve("corpus");
    private static final Path GOLDEN_FILE = EVALS_DIR.resolve("cases").resolve("answer-golden.json");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode goldenRoot;
    private static final Map<String, String> corpusTexts = new LinkedHashMap<>();
    private static final Map<String, String> corpusChunkDigests = new LinkedHashMap<>();

    @BeforeAll
    static void loadGoldenAndCorpus() throws Exception {
        goldenRoot = MAPPER.readTree(GOLDEN_FILE.toFile());
        try (var stream = Files.list(CORPUS_DIR)) {
            for (Path file : stream.filter(p -> {
                String n = p.getFileName().toString();
                return n.endsWith(".md") || n.endsWith(".txt");
            }).sorted().toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                corpusTexts.put(file.getFileName().toString(), text);
                // R1 语料硬约束复核：单 chunk（答要要点可推导性锚定在整篇语料上）
                var chunks = new com.gewu.module.knowledge.service.DocumentParseService(
                        java.util.List.of(new com.gewu.module.knowledge.service.extractor.PdfTextExtractor(),
                            new com.gewu.module.knowledge.service.extractor.DocxTextExtractor(),
                            new com.gewu.module.knowledge.service.extractor.PlainTextExtractor()),
                        new com.gewu.module.knowledge.service.extractor.PdfTextExtractor())
                        .chunkText(text, Files.size(file));
                assertThat(chunks).as("语料 %s 应保持单 chunk（R1 硬约束）", file.getFileName())
                        .hasSize(1);
                corpusChunkDigests.put(file.getFileName().toString(),
                        com.gewu.module.evals.service.EvalDigests.sha256Prefix16(chunks.get(0)));
            }
        }
    }

    private static Path locateEvalsDir() {
        Path base = Path.of("").toAbsolutePath();
        while (base != null) {
            Path candidate = base.resolve("database").resolve("evals");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            base = base.getParent();
        }
        throw new IllegalStateException("未找到 database/evals 目录");
    }

    @Test
    void 标注格式完整() {
        JsonNode cases = goldenRoot.path("cases");
        assertThat(cases.isArray()).isTrue();
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode c : cases) {
            String id = c.path("id").asText();
            assertThat(id).as("用例 id 非空").isNotBlank();
            assertThat(ids.add(id)).as("用例 id 重复: %s", id).isTrue();
            assertThat(c.path("query").asText()).as("query 非空: %s", id).isNotBlank();
            assertThat(c.path("referenceDoc").asText()).as("referenceDoc 非空: %s", id).isNotBlank();
            JsonNode points = c.path("expectPoints");
            assertThat(points.isArray() && points.size() > 0)
                    .as("expectPoints 非空: %s", id).isTrue();
            for (JsonNode p : points) {
                assertThat(p.path("point").asText()).as("point 描述非空: %s", id).isNotBlank();
                JsonNode keywords = p.path("keywords");
                assertThat(keywords.isArray() && keywords.size() > 0)
                        .as("keywords 非空: %s / %s", id, p.path("point").asText()).isTrue();
            }
        }
    }

    @Test
    void 期望要点可从语料推导() {
        StringBuilder violations = new StringBuilder();
        for (JsonNode c : goldenRoot.path("cases")) {
            String id = c.path("id").asText();
            String docName = c.path("referenceDoc").asText();
            assertThat(corpusTexts).as("referenceDoc 在语料中存在: %s / %s", id, docName)
                    .containsKey(docName);
            // 与 AnswerPointMatcher 同源归一化：转小写 + 去空白
            String corpus = corpusTexts.get(docName).toLowerCase().replaceAll("\\s+", "");
            for (JsonNode p : c.path("expectPoints")) {
                boolean derivable = false;
                for (JsonNode kw : p.path("keywords")) {
                    String k = kw.asText().toLowerCase().replaceAll("\\s+", "");
                    if (!k.isEmpty() && corpus.contains(k)) {
                        derivable = true;
                        break;
                    }
                }
                if (!derivable) {
                    violations.append(id).append(" / [").append(p.path("point").asText())
                            .append("] 无任一 keyword 命中语料\n");
                }
            }
        }
        assertThat(violations.toString()).as("期望要点须可从语料推导").isEmpty();
    }

    @Test
    void 黄金集规模与四类场景覆盖达标() {
        JsonNode cases = goldenRoot.path("cases");
        assertThat(cases.size()).as("首批黄金集 ≥ 20 条").isGreaterThanOrEqualTo(20);
        Map<String, Integer> byCategory = new LinkedHashMap<>();
        for (JsonNode c : cases) {
            byCategory.merge(c.path("category").asText(), 1, Integer::sum);
        }
        assertThat(byCategory.keySet()).as("四类场景齐备（复用 P0 语料四类）")
                .contains("proper-noun", "model", "code", "semantic");
        byCategory.forEach((k, v) -> assertThat(v).as("场景 %s 至少 3 条", k).isGreaterThanOrEqualTo(3));
    }

    /**
     * V2.13.0 收尾 #5：capability 语义覆盖配比守卫——每个能力 ID 至少 5 条，
     * 防未来扩容漏掉某类考题（灵感：参考仓 taxonomy profile 机制）。
     */
    @Test
    void capability语义覆盖配比达标() {
        JsonNode cases = goldenRoot.path("cases");
        Map<String, Integer> byCapability = new LinkedHashMap<>();
        for (JsonNode c : cases) {
            String cap = c.path("capability").asText("");
            assertThat(cap).as("capability 非空: %s", c.path("id").asText()).isNotBlank();
            byCapability.merge(cap, 1, Integer::sum);
        }
        assertThat(byCapability.keySet()).as("能力覆盖 ID 齐备")
                .contains("rag.grounding", "refusal.boundary", "robustness.distractor");
        byCapability.forEach((k, v) -> assertThat(v).as("能力 %s 至少 5 条", k).isGreaterThanOrEqualTo(5));
    }
}
