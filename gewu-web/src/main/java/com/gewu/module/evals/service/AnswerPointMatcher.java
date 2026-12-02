package com.gewu.module.evals.service;

import java.util.ArrayList;
import java.util.List;

/**
 * V2.12.0 R4 T4.2：规则要点匹配计分（纯函数，可单测）。
 *
 * <p>评分规则（黄金集 scoringRule 同源）：要点命中任一 keywords 变体即计分；
 * 匹配前对「回答」与「关键词」做归一化——转小写 + 去除所有空白字符（含全角空格）——
 * 再做子串包含判定。归一化消解中英文混排的空格差异（如「java -jar」vs「java -  jar」）
 * 与大小写差异（如「IPv6」vs「ipv6」），不引入分词依赖（保持评测零外部服务）。</p>
 */
public final class AnswerPointMatcher {

    private AnswerPointMatcher() {
    }

    /** 归一化：转小写 + 去除所有空白字符 */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase().replaceAll("\\s+", "");
    }

    /** 单要点判定：任一 keyword 归一化后被回答包含即命中（keywords 空 = 不命中，防空标注作弊） */
    public static boolean isPointHit(List<String> keywords, String answer) {
        if (keywords == null || keywords.isEmpty()) {
            return false;
        }
        String normalizedAnswer = normalize(answer);
        if (normalizedAnswer.isEmpty()) {
            return false;
        }
        for (String keyword : keywords) {
            if (keyword == null || keyword.isBlank()) {
                continue;
            }
            if (normalizedAnswer.contains(normalize(keyword))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 逐要点计分。
     *
     * @param keywordsPerPoints 每个要点的 keywords 变体清单（顺序与要点一致）
     * @param answer            待评回答
     * @return 逐要点命中位（true=命中），顺序与入参一致
     */
    public static List<Boolean> scorePoints(List<List<String>> keywordsPerPoints, String answer) {
        List<Boolean> hits = new ArrayList<>(keywordsPerPoints == null ? 0 : keywordsPerPoints.size());
        if (keywordsPerPoints == null) {
            return hits;
        }
        for (List<String> keywords : keywordsPerPoints) {
            hits.add(isPointHit(keywords, answer));
        }
        return hits;
    }

    /** 要点召回 = 命中要点数 / 要点总数（要点总数 0 时返回 0，防除零） */
    public static double pointRecall(List<Boolean> hits) {
        if (hits == null || hits.isEmpty()) {
            return 0.0;
        }
        long hitCount = hits.stream().filter(Boolean::booleanValue).count();
        return (double) hitCount / hits.size();
    }

    /**
     * V2.13.0 收尾 #3：拒答型回答的词法反幻觉信号（确定性，与 judge 语义评审互补）。
     * 拒答场景下回答不应包含具体事实（数字/版本号/比例/金额/日期/型号规格）——
     * 出现任一模式即疑似编造。仅作标记透出，不改门禁判定。
     * 灵感：参考仓 discovery-eval 的 scope-leak 短语清单模式（词法信号确定性优先）。
     */
    public static boolean containsConcreteFactPattern(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        String norm = normalize(answer);
        // 数字+量纲/单位/百分号/版本号/日期（「600元」「v2.4.7」「百分之八十」「30天」「2026年」）
        return norm.matches(".*\\d+(\\.\\d+)*(元|天|小时|分钟|台|克|瓦|分贝|千克|米|%)|"
                + ".*v\\d+(\\.\\d+){1,2}|"
                + ".*百分之[一二三四五六七八九十百]+|"
                + ".*\\d{4}年|"
                + ".*\\d+(\\.\\d+){2,}.*");
    }
}
