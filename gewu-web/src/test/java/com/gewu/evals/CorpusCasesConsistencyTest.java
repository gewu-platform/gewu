package com.gewu.evals;

import com.gewu.module.knowledge.search.ChineseTokenizer;
import com.gewu.module.knowledge.service.DocumentParseService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.12.0 R1 T1.0/T1.1：语料 ↔ 评测集一致性守卫（纯 JUnit，无 Spring）。
 *
 * <p>保证三件事：</p>
 * <ol>
 *   <li>语料文档切块后仍是单 chunk，且 chunk 内容摘要（SHA-256 前 16 位）与评测集
 *       contentDigest 锚定一致——摘要锚定随语料/切块算法漂移会在此处即时失败；</li>
 *   <li>评测集规模与四类场景配比达标（≥40 条，四类各 ≥10）；</li>
 *   <li>断言锚定禁止 chunkId；query 分词（jieba AND 语义）全部落在期望文档 token 集内，
 *       保证 BM25 路可命中，评测信号不因漏词失真。</li>
 * </ol>
 */
class CorpusCasesConsistencyTest {

    private static final Path EVALS_DIR = locateEvalsDir();
    private static final Path CORPUS_DIR = EVALS_DIR.resolve("corpus");
    private static final Path CASES_FILE = EVALS_DIR.resolve("cases").resolve("retrieval-cases.json");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DocumentParseService PARSE_SERVICE = new DocumentParseService(
            List.of(new com.gewu.module.knowledge.service.extractor.PdfTextExtractor(),
                new com.gewu.module.knowledge.service.extractor.DocxTextExtractor(),
                new com.gewu.module.knowledge.service.extractor.PlainTextExtractor()),
            new com.gewu.module.knowledge.service.extractor.PdfTextExtractor());

    private static JsonNode casesRoot;
    private static final Map<String, String> corpusChunkDigests = new LinkedHashMap<>();
    private static final Map<String, Set<String>> corpusChunkTokens = new LinkedHashMap<>();

    @BeforeAll
    static void loadCorpusAndCases() throws Exception {
        casesRoot = MAPPER.readTree(CASES_FILE.toFile());
        try (var stream = Files.list(CORPUS_DIR)) {
            for (Path file : stream.filter(p -> {
                String n = p.getFileName().toString();
                return n.endsWith(".md") || n.endsWith(".txt");
            }).sorted().toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n"); // CRLF/LF 归一化：本地与 CI checkout 换行差异不影响 digest 锚定
                long fileSize = Files.size(file);
                List<String> chunks = PARSE_SERVICE.chunkText(text, fileSize);
                assertThat(chunks).as("语料 %s 应为单 chunk（评测集 digest 锚定前提）", file.getFileName())
                        .hasSize(1);
                String content = chunks.get(0);
                corpusChunkDigests.put(file.getFileName().toString(),
                        com.gewu.module.evals.service.EvalDigests.sha256Prefix16(content));
                corpusChunkTokens.put(file.getFileName().toString(),
                        new HashSet<>(Arrays.asList(ChineseTokenizer.tokenize(content).split(" "))));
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
    void 评测集规模与四类场景配比达标() {
        JsonNode cases = casesRoot.path("cases");
        assertThat(cases.isArray()).isTrue();
        assertThat(cases.size()).as("评测用例总数 ≥ 40").isGreaterThanOrEqualTo(40);

        Map<String, Integer> byCategory = new LinkedHashMap<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode c : cases) {
            assertThat(c.path("id").asText()).as("用例 id 非空").isNotBlank();
            assertThat(ids.add(c.path("id").asText())).as("用例 id 重复: %s", c.path("id").asText()).isTrue();
            assertThat(c.path("query").asText()).as("query 非空").isNotBlank();
            assertThat(c.path("topK").asInt(0)).as("topK ≥ 1").isGreaterThanOrEqualTo(1);
            assertThat(c.path("expect").isArray() && c.path("expect").size() > 0)
                    .as("expect 非空: %s", c.path("id").asText()).isTrue();
            byCategory.merge(c.path("category").asText(), 1, Integer::sum);
        }
        assertThat(byCategory.keySet()).as("四类场景齐备")
                .contains("proper-noun", "model", "code", "semantic");
        byCategory.forEach((k, v) -> assertThat(v).as("场景 %s 用例数 ≥ 10", k).isGreaterThanOrEqualTo(10));
    }

    @Test
    void 断言锚定不使用chunkId且digest与语料一致() {
        assertThat(corpusChunkDigests).as("语料非空").isNotEmpty();

        // JSON 原文中禁止出现 chunkId 锚定（迁移重放不稳定）
        String raw;
        try {
            raw = Files.readString(CASES_FILE, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        assertThat(raw).as("评测集禁止 chunkId 锚定").doesNotContain("chunkId");

        for (JsonNode c : casesRoot.path("cases")) {
            for (JsonNode e : c.path("expect")) {
                String docName = e.path("docName").asText(null);
                String digest = e.path("contentDigest").asText(null);
                assertThat(docName).as("docName 非空: %s", c.path("id").asText()).isNotBlank();
                assertThat(digest).as("contentDigest 非空: %s", c.path("id").asText()).isNotBlank();
                assertThat(corpusChunkDigests).as("期望文档在语料中存在: %s", docName).containsKey(docName);
                assertThat(digest)
                        .as("digest 与语料 chunk 实际摘要一致: %s / %s", c.path("id").asText(), docName)
                        .isEqualTo(corpusChunkDigests.get(docName));
            }
        }
    }

    @Test
    void 每条query的分词全部落在期望文档token集内() {
        List<String> violations = new ArrayList<>();
        for (JsonNode c : casesRoot.path("cases")) {
            String query = c.path("query").asText();
            for (JsonNode e : c.path("expect")) {
                String docName = e.path("docName").asText();
                Set<String> docTokens = corpusChunkTokens.get(docName);
                String[] queryTokens = ChineseTokenizer.toTsQuery(query).split("&");
                for (String t : queryTokens) {
                    if (!docTokens.contains(t)) {
                        // BM25 为 to_tsquery AND 语义：任一 token 缺失即整条不命中
                        violations.add(c.path("id").asText() + " token[" + t + "] 不在 " + docName);
                    }
                }
            }
        }
        assertThat(violations).as("query 分词 AND 覆盖缺口").isEmpty();
    }
}
