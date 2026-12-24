package com.gewu.module.knowledge.service.extractor;

import com.gewu.module.knowledge.service.DocumentParseLimits;
import com.gewu.module.knowledge.service.DocumentTextExtractor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * V2.22.1 P2：明文抽取器（txt / md / csv——均为 UTF-8 文本；csv 留原样，
 * 结构化语义交给模型自行理解）。
 *
 * <p>资源上限：明文流读入硬上限 + 超长截断（防超长行/异常流）。</p>
 */
@Slf4j
@Component
public class PlainTextExtractor implements DocumentTextExtractor {

    @Override
    public Set<String> extensions() {
        return Set.of("txt", "md", "csv");
    }

    @Override
    public String extract(String fileName, InputStream in, DocumentParseLimits limits) throws IOException {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        long total = 0;
        while ((n = in.read(chunk)) != -1) {
            total += n;
            if (total > limits.maxStreamBytes()) {
                throw new IllegalArgumentException("文本文件超限（> " + limits.maxStreamBytes() / 1024 / 1024
                        + "MB），拒绝解析");
            }
            buf.write(chunk, 0, n);
        }
        String text = buf.toString(StandardCharsets.UTF_8);
        if (text.length() > limits.maxTextChars()) {
            log.warn("[A2] 纯文本超长（{} 字符），截断至 {}", text.length(), limits.maxTextChars());
            text = text.substring(0, limits.maxTextChars());
        }
        return text;
    }
}
