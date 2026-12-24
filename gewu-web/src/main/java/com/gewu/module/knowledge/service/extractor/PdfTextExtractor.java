package com.gewu.module.knowledge.service.extractor;

import com.gewu.module.knowledge.service.DocumentParseLimits;
import com.gewu.module.knowledge.service.DocumentTextExtractor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;

/**
 * V2.22.1 P2：PDF 文本抽取器（内置实现，自 DocumentParseService 迁出）。
 *
 * <p>资源上限：页数超限拒绝（zip 炸弹防护——PDF 压缩容器解压后可放大于数十倍）。</p>
 *
 * <p>P1 扫描件降级配套：{@link #renderPagesAsBase64Png} 供对话链路在
 * 「文本不足 minPdfTextChars」时把页面渲染为 PNG 交给视觉模型。</p>
 */
@Slf4j
@Component
public class PdfTextExtractor implements DocumentTextExtractor {

    @Override
    public Set<String> extensions() {
        return Set.of("pdf");
    }

    @Override
    public String extract(String fileName, InputStream in, DocumentParseLimits limits) throws IOException {
        byte[] pdfBytes = in.readAllBytes();
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            if (doc.getNumberOfPages() > limits.maxPdfPages()) {
                throw new IllegalArgumentException("PDF 页数超限（" + doc.getNumberOfPages() + " > "
                        + limits.maxPdfPages() + "），拒绝解析");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            return stripper.getText(doc);
        }
    }

    /**
     * P1 扫描件降级：按页渲染为 PNG（base64），页数受 maxPages 限制。
     *
     * @return 页图列表（page 从 1 起）
     */
    public List<PdfPageImage> renderPagesAsBase64Png(InputStream in, int maxPages) throws IOException {
        byte[] pdfBytes = in.readAllBytes();
        List<PdfPageImage> pages = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            int total = doc.getNumberOfPages();
            PDFRenderer renderer = new PDFRenderer(doc);
            int limit = Math.min(total, maxPages);
            for (int i = 0; i < limit; i++) {
                var image = renderer.renderImageWithDPI(i, 110); // 屏幕级 DPI，控内存
                var baos = new java.io.ByteArrayOutputStream();
                javax.imageio.ImageIO.write(image, "png", baos);
                pages.add(new PdfPageImage(i + 1, Base64.getEncoder().encodeToString(baos.toByteArray())));
            }
            if (total > maxPages) {
                log.warn("[PdfExtractor] 页图渲染截断：total={}, rendered={}", total, limit);
            }
        }
        return pages;
    }

    /** PDF 页图（对话链路注入 vision 模型用） */
    public record PdfPageImage(int page, String pngBase64) {
    }
}
