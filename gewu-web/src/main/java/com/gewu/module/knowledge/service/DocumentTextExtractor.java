package com.gewu.module.knowledge.service;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;

/**
 * V2.22.1 P2：文档文本抽取插件接口（对标 OpenClaw document-extractor 插件体系）。
 *
 * <p>实现方式：声明为 Spring Bean 即自动注册——DocumentParseService 注入
 * {@code List<DocumentTextExtractor>}，按扩展名路由到首个支持的实现；
 * 多实现支持同一扩展名时按 {@link #order()} 升序取首个。</p>
 *
 * <p>约定：实现只做「字节流 → 纯文本」，不做切片（切片归知识库摄入）与注入（归对话链路）；
 * 超限直接抛 {@link IllegalArgumentException}（调用方决定降级策略）。</p>
 */
public interface DocumentTextExtractor {

    /** 支持的文件扩展名（小写、无点），如 {"pdf"} */
    Set<String> extensions();

    /** 执行顺序（同扩展名多实现时升序取首个）；内置实现使用默认值 */
    default int order() {
        return 100;
    }

    /**
     * 抽取纯文本。
     *
     * @param fileName 原始文件名（含扩展名，用于格式判定）
     * @param in       文件字节流（实现负责关闭）
     * @param limits   资源上限（页数/字符数/流字节，防 zip 炸弹与超大文件打爆堆）
     * @return 抽取出的纯文本（可为空串，表示无文本——扫描件等）
     */
    String extract(String fileName, InputStream in, DocumentParseLimits limits) throws IOException;
}
