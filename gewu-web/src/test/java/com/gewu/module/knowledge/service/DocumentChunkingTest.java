package com.gewu.module.knowledge.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.18.0/F-1.3：分块工程化——Markdown 表格感知 + token 口径聚合。
 */
class DocumentChunkingTest {

    private final DocumentParseService service = new DocumentParseService(
            List.of(new com.gewu.module.knowledge.service.extractor.PdfTextExtractor(),
                new com.gewu.module.knowledge.service.extractor.DocxTextExtractor(),
                new com.gewu.module.knowledge.service.extractor.PlainTextExtractor()),
            new com.gewu.module.knowledge.service.extractor.PdfTextExtractor());

    static boolean isTableRowStatic(String line) {
        String t = line.strip();
        return t.startsWith("|") && t.endsWith("|") && t.length() >= 2;
    }

    @Test
    @DisplayName("token 估算：中文 1 字 1 token，英文 4 字符 1 token")
    void tokenEstimate() {
        assertEquals(4, DocumentParseService.estimateTokens("记忆向量"));
        // "记忆" = 2 token；"abcd" = 4 字符 → 1 token；合计 3
        assertEquals(3, DocumentParseService.estimateTokens("记忆abcd"));
    }

    @Test
    @DisplayName("Markdown 表格不被切散：整表落在同一 chunk")
    void tableStaysAtomic() {
        String table = "| 列1 | 列2 |\n| --- | --- |\n| a | b |\n| c | d |";
        String text = "前文段落。\n\n" + table + "\n\n后文段落。";
        List<String> chunks = service.chunkText(text, 800);
        String chunkWithTable = chunks.stream()
                .filter(c -> c.contains("| 列1 | 列2 |")).findFirst().orElse("");
        assertFalse(chunkWithTable.isEmpty(), "表格应出现在某个 chunk 中");
        assertTrue(chunkWithTable.contains("| a | b |"));
        assertTrue(chunkWithTable.contains("| c | d |"));
    }

    @Test
    @DisplayName("超大表格：整表原子独占 chunk（不按字符切散，行不丢失）")
    void oversizeTableAtomic() {
        StringBuilder table = new StringBuilder("| 序号 | 内容 |\n| --- | --- |\n");
        for (int i = 0; i < 200; i++) {
            table.append("| ").append(i).append(" | 这是一段很长的单元格内容用来撑大表格体积 | \n");
        }
        List<String> chunks = service.chunkText(table.toString(), 200);
        assertTrue(chunks.stream().anyMatch(c -> c.contains("| 序号 | 内容 |")));
        int totalRows = chunks.stream()
                .mapToInt(c -> (int) c.lines().filter(DocumentChunkingTest::isTableRowStatic).count())
                .sum();
        assertEquals(202, totalRows, "表格行不丢失不重复");
    }

    @Test
    @DisplayName("token 口径聚合：英文长文按 token 收口")
    void tokenBasedAggregation() {
        String para = "a ".repeat(300); // ~600 字符 ≈ 150 token
        String text = para + "\n\n" + para + "\n\n" + para;
        List<String> chunks = service.chunkText(text, 100, 10);
        assertTrue(chunks.size() >= 3, "应产生 ≥3 个 chunk，实际 " + chunks.size());
    }

    @Test
    @DisplayName("纯中文文本：切分不丢内容（回归保护）")
    void chineseRegression() {
        String text = "这是一段纯中文的测试文本。\n\n第二段也是中文内容，用于验证分块数量与旧口径一致。";
        List<String> chunks = service.chunkText(text, 100, 10);
        assertFalse(chunks.isEmpty());
        String joined = String.join("", chunks).replaceAll("\\s", "");
        assertEquals(text.replaceAll("\\s", ""), joined, "切分不丢内容");
    }
}
