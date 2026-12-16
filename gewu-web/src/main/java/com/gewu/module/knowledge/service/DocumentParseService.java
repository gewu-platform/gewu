package com.gewu.module.knowledge.service;

import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 文档解析服务
 *
 * 支持 PDF / DOCX / TXT / MD 四种格式；
 * 切片策略：按段落聚合 + 动态 chunk size（大文件大块省 API，小文件小块提精度）+ 10% 重叠
 */
@Slf4j
@Service
public class DocumentParseService {

    /**
     * 根据文件大小动态计算 chunk size（字符数），平衡语义完整性与 API 调用量。
     *
     * 原则：
     *   - 大文件用更大 chunk → 减少块数 → 降低 embedding API 调用总量
     *   - 小文件用较小 chunk → 提高检索精度
     *   - 火山 API 限流 QPS≈5，需控制总块数在 100-200 以内
     */
    private static int calcChunkSize(long fileSize) {
        // 估算文本量：PDF/DOCX 纯文本约占文件大小的 5-15%，取 10%
        long estimatedTextBytes = Math.max(fileSize / 10, 1);

        if (estimatedTextBytes <= 5_000)       return 800;   // 极小文档（<50KB）
        if (estimatedTextBytes <= 20_000)      return 1024;  // 小文档（50KB-200KB）
        if (estimatedTextBytes <= 50_000)      return 1536;  // 中等（200KB-500KB）
        if (estimatedTextBytes <= 100_000)     return 2048;  // 较大（500KB-1MB）
        if (estimatedTextBytes <= 500_000)     return 3072;  // 大文档（1MB-5MB）
        if (estimatedTextBytes <= 1_000_000)   return 4096;  // 超大（5MB-10MB）
        return 4096;  // 巨型文档（>10MB），最大 chunk
    }

    private static int calcOverlap(int chunkSize) {
        // overlap 为 chunk 的 10%（至少 50 字符）
        return Math.max(chunkSize / 10, 50);
    }

    /**
     * V2.17.2/A2：解析阶段资源上限（防 zip 炸弹 / 超大文件打爆堆）。
     * <p>上传入口已有 multipart 50MB 限制；但 PDF/DOCX 是压缩容器，
     * 解压后内容可达原文件数十倍（zip bomb），此处按解压后内容再限一道：</p>
     * <ul>
     *   <li>PDF：页数 ≤ {@value #MAX_PDF_PAGES}（Loader 加载后检查，超限拒绝）</li>
     *   <li>纯文本/MD：全量读内存前先限长（读入后检查，超限截断并告警）</li>
     * </ul>
     */
    private static final int MAX_PDF_PAGES = 500;
    private static final int MAX_TEXT_CHARS = 5_000_000; // 解压后纯文本 ≤ 5M 字符（约 10MB UTF-8）
    private static final long MAX_STREAM_BYTES = 60L * 1024 * 1024; // 明文流读入硬上限 60MB

    public String extractText(Path filePath) throws IOException {
        return extractText(filePath.toString(), Files.newInputStream(filePath));
    }

    /**
     * 流式解析入口（V2.5.0 M1.1.1）：文件本体已迁移 MinIO，
     * 调用方经 {@code FileStorage.get(objectKey)} 取流后传入；扩展名从文件名推导。
     */
    public String extractText(String fileName, InputStream in) throws IOException {
        String ext = getFileExtension(fileName).toLowerCase();
        try (in) {
            return switch (ext) {
                case "pdf" -> extractFromPdf(in);
                case "docx" -> extractFromDocx(in);
                case "txt", "md" -> extractFromPlainText(in);
                default -> throw new IllegalArgumentException("Unsupported file type: " + ext);
            };
        }
    }

    public List<String> chunkText(String text, long fileSize) {
        int chunkSize = calcChunkSize(fileSize);
        int overlap = calcOverlap(chunkSize);
        log.info("[chunk] textLength={}, fileSize={}, chunkSize={}, overlap={}, estimatedChunks={}",
                text.length(), fileSize, chunkSize, overlap, text.length() / (chunkSize - overlap));
        return chunkText(text, chunkSize, overlap);
    }


    /**
     * V2.18.0/F-1.3：近 token 估算——CJK 字符 ≈1 token，其余 ≈4 字符/token。
     * 聚合比较改用 token 口径（中英混排下 chunk 的 token 密度更均匀；纯中文与原字符口径基本一致）。
     */
    static int estimateTokens(String s) {
        if (s == null || s.isEmpty()) return 0;
        int cjk = 0;
        int other = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF)
                    || (c >= 0x3000 && c <= 0x303F) || (c >= 0xFF00 && c <= 0xFFEF)) {
                cjk++;
            } else {
                other++;
            }
        }
        return cjk + (other + 3) / 4;
    }

    /** 行是否为 Markdown 表格行（strip 后 | 开头且 | 结尾） */
    private static boolean isTableRow(String line) {
        String t = line.strip();
        return t.startsWith("|") && t.endsWith("|") && t.length() >= 2;
    }

    /**
     * V2.18.0/F-1.3：按行扫成块——连续表格行聚合为「表格原子块」，其余按空行分段。
     * 返回 [blockText, isTable(1/0)] 对。
     */
    private List<String[]> toBlocks(String text) {
        List<String[]> blocks = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        StringBuilder table = new StringBuilder();
        StringBuilder para = new StringBuilder();
        for (String line : lines) {
            if (isTableRow(line)) {
                if (para.length() > 0) {
                    blocks.add(new String[]{para.toString().strip(), "0"});
                    para = new StringBuilder();
                }
                table.append(line.strip()).append('\n');
            } else {
                if (table.length() > 0) {
                    blocks.add(new String[]{table.toString().strip(), "1"});
                    table = new StringBuilder();
                }
                para.append(line).append('\n');
            }
        }
        if (table.length() > 0) blocks.add(new String[]{table.toString().strip(), "1"});
        if (para.length() > 0) blocks.add(new String[]{para.toString().strip(), "0"});
        return blocks;
    }

    List<String> chunkText(String text, int chunkSize, int overlap) {        List<String> chunks = new ArrayList<>();
        if (text == null || text.isBlank()) return chunks;

        // V2.18.0/F-1.3：块化扫描（表格原子块）+ token 口径聚合
        List<String[]> blocks = toBlocks(text);
        StringBuilder currentChunk = new StringBuilder();

        for (String[] pair : blocks) {
            String trimmed = pair[0];
            boolean isTable = "1".equals(pair[1]);
            if (trimmed.isEmpty()) continue;

            int blockTokens = estimateTokens(trimmed);
            boolean fits = estimateTokens(currentChunk.toString()) + blockTokens <= chunkSize;

            if (isTable) {
                // 表格原子块：合不下先 flush 当前 chunk；自身超限也保持整表（不切散行列）
                if (!fits && currentChunk.length() > 0) {
                    chunks.add(currentChunk.toString());
                    currentChunk = new StringBuilder();
                }
                if (currentChunk.length() > 0) currentChunk.append("\n\n");
                currentChunk.append(trimmed);
                // 表格后总是独立收口（防后续段落把表挤过限）
                chunks.add(currentChunk.toString());
                currentChunk = new StringBuilder();
                continue;
            }

            if (!fits && currentChunk.length() > 0) {
                chunks.add(currentChunk.toString());
                String overlapStr = currentChunk.length() > overlap
                        ? currentChunk.substring(currentChunk.length() - overlap)
                        : currentChunk.toString();
                currentChunk = new StringBuilder(overlapStr);
            }

            if (currentChunk.length() > 0) {
                currentChunk.append("\n\n");
            }
            currentChunk.append(trimmed);
        }

        if (currentChunk.length() > 0) {
            chunks.add(currentChunk.toString());
        }

        // 表格原子块不参与 splitIfTooLong（避免切散行列）；其余超限块仍按字符兜底切分
        List<String> out = new ArrayList<>();
        for (String c : chunks) {
            if (c.lines().allMatch(DocumentParseService::isTableRow)) {
                out.add(c);
            } else {
                out.addAll(splitIfTooLong(c, chunkSize, overlap));
            }
        }
        return out;
    }

    private List<String> splitIfTooLong(String text, int chunkSize, int overlap) {
        List<String> result = new ArrayList<>();
        if (text.length() <= chunkSize) {
            result.add(text);
            return result;
        }
        for (int i = 0; i < text.length(); i += chunkSize - overlap) {
            int end = Math.min(i + chunkSize, text.length());
            result.add(text.substring(i, end));
            if (end == text.length()) break;
        }
        return result;
    }

    private String extractFromPdf(InputStream is) throws IOException {
        byte[] pdfBytes = is.readAllBytes();
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            // V2.17.2/A2：页数上限（zip 炸弹防护——PDF 压缩容器解压后可放大于数十倍）
            if (doc.getNumberOfPages() > MAX_PDF_PAGES) {
                throw new IllegalArgumentException("PDF 页数超限（" + doc.getNumberOfPages() + " > "
                        + MAX_PDF_PAGES + "），拒绝解析");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            return stripper.getText(doc);
        }
    }

    private String extractFromDocx(InputStream is) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(is)) {
            StringBuilder sb = new StringBuilder();
            for (XWPFParagraph p : doc.getParagraphs()) {
                sb.append(p.getText()).append("\n");
                // V2.17.2/A2：DOCX 解压后文本上限（逐段累积检查，超限拒绝）
                if (sb.length() > MAX_TEXT_CHARS) {
                    throw new IllegalArgumentException("DOCX 解压后文本超限（> " + MAX_TEXT_CHARS
                            + " 字符），拒绝解析");
                }
            }
            return sb.toString();
        }
    }

    private String extractFromPlainText(InputStream is) throws IOException {
        // V2.17.2/A2：明文流读入硬上限（配合 multipart 50MB，双保险防超长行/异常流）
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        long total = 0;
        while ((n = is.read(chunk)) != -1) {
            total += n;
            if (total > MAX_STREAM_BYTES) {
                throw new IllegalArgumentException("文本文件超限（> " + MAX_STREAM_BYTES / 1024 / 1024
                        + "MB），拒绝解析");
            }
            buf.write(chunk, 0, n);
        }
        String text = buf.toString(StandardCharsets.UTF_8);
        if (text.length() > MAX_TEXT_CHARS) {
            log.warn("[A2] 纯文本超长（{} 字符），截断至 {}", text.length(), MAX_TEXT_CHARS);
            text = text.substring(0, MAX_TEXT_CHARS);
        }
        return text;
    }

    private String getFileExtension(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(dot + 1) : "";
    }
}
