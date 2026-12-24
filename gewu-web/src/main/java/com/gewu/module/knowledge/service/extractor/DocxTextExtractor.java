package com.gewu.module.knowledge.service.extractor;

import com.gewu.module.knowledge.service.DocumentParseLimits;
import com.gewu.module.knowledge.service.DocumentTextExtractor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;

/**
 * V2.22.1 P2：DOCX 文本抽取器（内置实现，自 DocumentParseService 迁出）。
 *
 * <p>资源上限：解压后文本逐段累积检查（zip 炸弹防护——DOCX 是压缩容器）。</p>
 */
@Slf4j
@Component
public class DocxTextExtractor implements DocumentTextExtractor {

    @Override
    public Set<String> extensions() {
        return Set.of("docx");
    }

    @Override
    public String extract(String fileName, InputStream in, DocumentParseLimits limits) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(in)) {
            StringBuilder sb = new StringBuilder();
            for (XWPFParagraph p : doc.getParagraphs()) {
                sb.append(p.getText()).append("\n");
                if (sb.length() > limits.maxTextChars()) {
                    throw new IllegalArgumentException("DOCX 解压后文本超限（> " + limits.maxTextChars()
                            + " 字符），拒绝解析");
                }
            }
            return sb.toString();
        }
    }
}
