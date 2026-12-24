package com.gewu.module.knowledge.service;

/**
 * V2.22.1 P2：文档抽取资源上限（防 zip 炸弹 / 超大文件打爆堆）。
 *
 * @param maxPdfPages    PDF 页数上限（加载后检查）
 * @param maxTextChars   解压后纯文本字符上限（超限截断或拒绝，由实现决定）
 * @param maxStreamBytes 明文字节流读入硬上限
 * @param minPdfTextChars PDF 文本字符下限：低于该值判定为扫描件（调用方触发页图降级）
 */
public record DocumentParseLimits(
        int maxPdfPages,
        int maxTextChars,
        long maxStreamBytes,
        int minPdfTextChars) {

    /** 知识库摄入口径（历史常量迁入）：500 页 / 5M 字符 / 60MB 流 */
    public static DocumentParseLimits ingestion() {
        return new DocumentParseLimits(500, 5_000_000, 60L * 1024 * 1024, 0);
    }

    /** 对话注入口径：同资源上限；minPdfTextChars 由调用方传入 */
    public static DocumentParseLimits chat(int minPdfTextChars) {
        return new DocumentParseLimits(500, 5_000_000, 60L * 1024 * 1024, minPdfTextChars);
    }
}
