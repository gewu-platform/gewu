package com.gewu.evals;

import com.gewu.GewuApplication;
import com.gewu.module.evals.dto.EvalCase;
import com.gewu.module.evals.dto.EvalCaseFile;
import com.gewu.module.evals.dto.EvalReport;
import com.gewu.module.evals.service.BaselineStore;
import com.gewu.module.evals.service.EvalDigests;
import com.gewu.module.evals.service.EvalPaths;
import com.gewu.module.evals.service.RetrievalEvalService;
import com.gewu.module.knowledge.entity.DocumentChunk;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.mapper.DocumentChunkMapper;
import com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper;
import com.gewu.module.knowledge.search.ChineseTokenizer;
import com.gewu.module.knowledge.service.DocumentParseService;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.setting.service.ModelProviderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.12.0 R1 T1.2/T1.3：检索评测 test-profile runner + 回归门禁。
 *
 * <p><b>运行方式</b>：显式开启（防无评测环境时误触发）——</p>
 * <pre>
 *   # 门禁比对（CI/发布前）：
 *   GEWU_EVALS_ENABLED=true mvn -o test -Dtest=RetrievalEvalGateTest
 *   # 首次记录基线（人工确认后显式执行，防顺手刷基线）：
 *   GEWU_EVALS_ENABLED=true GEWU_EVALS_UPDATE_BASELINE=true mvn -o test -Dtest=RetrievalEvalGateTest
 * </pre>
 *
 * <p><b>红线约束</b>：进程内调 Service 层（{@link KnowledgeBaseService#hybridSearch}），
 * 不起容器、不起 web 端口（webEnvironment=NONE）。评测环境不满足（无 DB/语料未引导）时
 * fail-closed 报错而非静默通过——门禁只由真实评测结果决定。</p>
 *
 * <p><b>路径分层</b>：报告与门禁均按本次实际生效检索路径（vector / bm25-only）分层；
 * 向量路可用性翻转时各自只与同层基线比对，不误报（详见
 * {@link RetrievalEvalService#LAYERING_NOTE}）。</p>
 */
@SpringBootTest(classes = GewuApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("evals")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@EnabledIf(value = "com.gewu.evals.RetrievalEvalGateTest#evalsExplicitlyEnabled",
        disabledReason = "评测 runner 为显式触发：设 GEWU_EVALS_ENABLED=true 开启（详见类注释）")
class RetrievalEvalGateTest {

    @Autowired
    private RetrievalEvalService retrievalEvalService;

    @Autowired
    private KnowledgeBaseService knowledgeBaseService;

    @Autowired
    private KnowledgeDocumentMapper documentMapper;

    @Autowired
    private DocumentChunkMapper chunkMapper;

    @Autowired
    private ModelProviderService modelProviderService;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DocumentParseService PARSE_SERVICE = new DocumentParseService(
            List.of(new com.gewu.module.knowledge.service.extractor.PdfTextExtractor(),
                new com.gewu.module.knowledge.service.extractor.DocxTextExtractor(),
                new com.gewu.module.knowledge.service.extractor.PlainTextExtractor()),
            new com.gewu.module.knowledge.service.extractor.PdfTextExtractor());

    /** 显式开关：仅 GEWU_EVALS_ENABLED=true 时执行（默认回归全绿基线不受影响） */
    static boolean evalsExplicitlyEnabled() {
        return "true".equalsIgnoreCase(System.getenv("GEWU_EVALS_ENABLED"));
    }

    /** 是否显式要求更新基线（GEWU_EVALS_UPDATE_BASELINE=true） */
    private static boolean updateBaselineRequested() {
        return "true".equalsIgnoreCase(System.getenv("GEWU_EVALS_UPDATE_BASELINE"));
    }

    /**
     * T1.0 语料 bootstrap：确保评测语料已在当前库索引完成（缺则进程内补齐）。
     * 走真实管线等价物：解析 → 切块 → 嵌入（ModelProviderService）→ 分词 → 落库，
     * 不经 MinIO（评测语料由测试进程直插，生产库引导用 bootstrap 脚本走 HTTP 上传）。
     */
    @Test
    @Order(1)
    void T1_0_评测语料已引导并完成索引() throws Exception {
        List<Path> corpusFiles = listCorpusFiles();
        assertThat(corpusFiles).as("语料目录非空").isNotEmpty();

        Set<String> corpusNames = corpusFiles.stream()
                .map(p -> p.getFileName().toString())
                .collect(Collectors.toSet());
        // 已就绪 = status=2 且 chunk 已落库（历史中断可能留下无 chunk 的孤儿文档，需重建）
        Set<String> indexed = new HashSet<>();
        List<Long> orphanDocIds = new ArrayList<>();
        for (KnowledgeDocument d : knowledgeBaseService.listDocuments()) {
            if (d.getStatus() == null || d.getStatus() != 2) {
                continue;
            }
            if (corpusNames.contains(d.getFileName())
                    && chunkMapper.selectByDocumentId(d.getId()).isEmpty()) {
                orphanDocIds.add(d.getId());
                continue;
            }
            indexed.add(d.getFileName());
        }
        for (Long orphanId : orphanDocIds) {
            System.out.println("[EVALS-BOOTSTRAP] 发现无 chunk 孤儿语料文档（历史中断残留），重建: id=" + orphanId);
            knowledgeBaseService.deleteDocument(orphanId);
        }

        List<Path> missing = corpusFiles.stream()
                .filter(p -> !indexed.contains(p.getFileName().toString())).toList();
        if (!missing.isEmpty()) {
            bootstrapCorpus(missing);
            // 复核
            Set<String> after = knowledgeBaseService.listDocuments().stream()
                    .filter(d -> d.getStatus() != null && d.getStatus() == 2)
                    .map(KnowledgeDocument::getFileName)
                    .collect(Collectors.toSet());
            assertThat(corpusNames).as("语料引导后仍未全部索引（检查 embedding 服务与库连通性）")
                    .allMatch(after::contains);
        }
    }

    /**
     * T1.2/T1.3 评测执行 + 回归门禁：跑评测集，门禁失败即断言失败（mvn 退出码非 0）。
     */
    @Test
    @Order(2)
    void T1_2_检索评测_门禁通过或显式写基线() throws Exception {
        boolean updateBaseline = updateBaselineRequested();
        EvalReport report = retrievalEvalService.run(updateBaseline);

        // 报告必须标注实际生效检索路径
        assertThat(report.getPathMode())
                .as("报告须标注检索路径")
                .isIn(BaselineStore.PATH_VECTOR, BaselineStore.PATH_BM25_ONLY, BaselineStore.PATH_UNAVAILABLE);
        assertThat(report.getTotal()).as("用例全部执行").isGreaterThanOrEqualTo(40);

        System.out.printf("%n[EVALS] pathMode=%s recall@4=%s mrr=%s total=%d updateBaseline=%s%n",
                report.getPathMode(), report.getRecallAt4(), report.getMrr(), report.getTotal(), updateBaseline);
        report.getCategoryStats().forEach((k, v) ->
                System.out.printf("[EVALS]   %s recall@4=%s mrr=%s cases=%d%n", k, v.get(0), v.get(1), v.get(2).intValue()));

        if (updateBaseline) {
            System.out.println("[EVALS] 基线已显式更新（GEWU_EVALS_UPDATE_BASELINE=true），跳过门禁比对");
            return;
        }
        assertThat(report.getBaselineComparison()).as("门禁模式必须产出基线比对").isNotNull();
        assertThat(report.getBaselineComparison().isPassed())
                .as("检索质量门禁未通过（详见 baselineComparison 与 [EVALS][GATE-FAIL] 日志）")
                .isTrue();
    }

    // ==================== 语料 bootstrap（测试内直插，等价真实管线） ====================

    private List<Path> listCorpusFiles() throws IOException {
        Path corpusDir = EvalPaths.locate("corpus", null);
        try (var stream = Files.list(corpusDir)) {
            return stream.filter(p -> {
                String n = p.getFileName().toString().toLowerCase();
                return n.endsWith(".md") || n.endsWith(".txt");
            }).sorted().toList();
        }
    }

    private void bootstrapCorpus(List<Path> files) {
        System.out.println("[EVALS-BOOTSTRAP] 补齐语料 " + files.size() + " 篇: "
                + files.stream().map(p -> p.getFileName().toString()).toList());
        for (Path file : files) {
            try {
                String fileName = file.getFileName().toString();
                String text = Files.readString(file, StandardCharsets.UTF_8);
                long fileSize = Files.size(file);
                List<String> chunks = PARSE_SERVICE.chunkText(text, fileSize);
                if (chunks.size() != 1) {
                    throw new IllegalStateException(
                            "语料 " + fileName + " 切块结果 " + chunks.size() + " chunk ≠ 1，评测 digest 锚定将失效");
                }

                KnowledgeDocument doc = new KnowledgeDocument();
                doc.setFileName(fileName);
                doc.setFileType(fileName.substring(fileName.lastIndexOf('.') + 1));
                doc.setFileSize(fileSize);
                doc.setStatus(2);
                doc.setChunkCount(1);
                doc.setCreatedBy("eval-bootstrap");
                // 评测语料为测试直插，不落 MinIO；filePath 仅作来源标记
                doc.setFilePath("evals/corpus/" + fileName);
                doc.setCreateTime(LocalDateTime.now());
                doc.setUpdateTime(LocalDateTime.now());
                documentMapper.insert(doc);

                String content = chunks.get(0);
                DocumentChunk chunk = new DocumentChunk();
                chunk.setDocumentId(doc.getId());
                chunk.setChunkIndex(0);
                chunk.setContent(content);
                chunk.setContentTokens(ChineseTokenizer.tokenize(content));
                chunk.setCreateTime(LocalDateTime.now());
                chunk.setUpdateTime(LocalDateTime.now());
                try {
                    var embedding = modelProviderService.getEmbeddingModel()
                            .embedAll(List.of(dev.langchain4j.data.segment.TextSegment.from(content)))
                            .content();
                    float[] vec = embedding.get(0).vector();
                    chunk.setDimension(vec.length);
                    chunk.setEmbedding(toVectorLiteral(vec));
                } catch (Exception e) {
                    // V2.13.0 收尾 #1：V13 后 embedding 列可空——CI/无嵌入环境降级 bm25-only 入库，
                    // 与 KnowledgeIndexingService 降级语义对齐（检索走 bm25 层，报告分层标注）
                    System.out.println("[EVALS-BOOTSTRAP] embedding 失败，bm25-only 降级: " + fileName
                            + "（" + e.getMessage() + "）");
                }
                chunkMapper.insertChunk(chunk);
                System.out.println("[EVALS-BOOTSTRAP] 已索引 " + fileName + " docId=" + doc.getId()
                        + " digest=" + EvalDigests.sha256Prefix16(content));
            } catch (Exception e) {
                throw new IllegalStateException("语料 bootstrap 失败: " + file, e);
            }
        }
    }

    private String toVectorLiteral(float[] vec) {
        StringBuilder sb = new StringBuilder(vec.length * 10);
        sb.append('[');
        for (int i = 0; i < vec.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vec[i]);
        }
        sb.append(']');
        return sb.toString();
    }
}
