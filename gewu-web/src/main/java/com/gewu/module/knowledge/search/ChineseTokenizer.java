package com.gewu.module.knowledge.search;

import com.huaban.analysis.jieba.JiebaSegmenter;
import com.huaban.analysis.jieba.JiebaSegmenter.SegMode;
import com.huaban.analysis.jieba.SegToken;

/**
 * V2.9.0 R1 T1.1：中文分词工具（jieba-analysis）
 *
 * <p>索引侧与查询侧必须使用同一分词口径：SEARCH 模式切词后空格拼接写入
 * {@code content_tokens}，查询时同样切词并用 {@code &} 拼接成 to_tsquery 表达式。
 * 仅保留字母/数字字符，避免标点进入 tsquery 造成语法错误。</p>
 *
 * <p>JiebaSegmenter 实例按线程隔离（内部词典为静态缓存，实例本身不保证线程安全）。</p>
 */
public final class ChineseTokenizer {

    private static final ThreadLocal<JiebaSegmenter> SEGMENTER =
            ThreadLocal.withInitial(JiebaSegmenter::new);

    private ChineseTokenizer() {
    }

    /**
     * 中文分词 → 空格分隔的词串（用于写 content_tokens）。
     */
    public static String tokenize(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        StringBuilder result = new StringBuilder();
        for (SegToken token : SEGMENTER.get().process(text, SegMode.SEARCH)) {
            String word = clean(token.word);
            if (word.isEmpty()) {
                continue;
            }
            if (result.length() > 0) {
                result.append(' ');
            }
            result.append(word);
        }
        return result.toString();
    }

    /**
     * 查询串 → PostgreSQL to_tsquery('simple', ...) 表达式（词与词用 & 连接）。
     * 无有效词时返回空串，调用方应直接跳过 BM25 查询。
     */
    public static String toTsQuery(String text) {
        return tokenize(text).replace(' ', '&');
    }

    /**
     * V2.12.2 C2/R1：查询串 → OR 连接的 to_tsquery 表达式（词与词用 | 连接）。
     * 仅用于 AND 命中不足 topK 时的第二阶段补充召回，不改变既有 AND 口径。
     */
    public static String toTsQueryOr(String text) {
        return tokenize(text).replace(' ', '|');
    }

    private static String clean(String word) {
        if (word == null || word.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(word.length());
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            // 只保留字母和数字：中文、英文型号、数字都能保留；标点/空白/引号被剔除
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }
}
