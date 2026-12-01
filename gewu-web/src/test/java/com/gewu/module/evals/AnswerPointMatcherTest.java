package com.gewu.module.evals;

import com.gewu.module.evals.service.AnswerPointMatcher;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.12.0 R4 T4.2：规则要点匹配计分单测（纯逻辑，无 Spring/无 LLM）。
 *
 * <p>覆盖：多变体任一命中即计分、大小写与空白归一化、未命中、要点级 recall 计算、
 * 空/边界输入（空回答、空 keywords 防作弊）。</p>
 */
class AnswerPointMatcherTest {

    @Test
    void 任一变体命中即该要点计分() {
        assertThat(AnswerPointMatcher.isPointHit(
                List.of("retry_backoff_ms", "3000"), "重试间隔 RETRY_BACKOFF_MS=3000 毫秒")).isTrue();
        assertThat(AnswerPointMatcher.isPointHit(
                List.of("retry_backoff_ms", "3000"), "每 3 秒重试一次（3000ms）")).isTrue();
        assertThat(AnswerPointMatcher.isPointHit(
                List.of("retry_backoff_ms", "3000"), "失败后立即重试")).isFalse();
    }

    @Test
    void 大小写与空白归一化后匹配() {
        // 大小写：IPv6 vs ipv6
        assertThat(AnswerPointMatcher.isPointHit(List.of("ipv6"), "计划引入 IPv6 前缀委派")).isTrue();
        // 空白：java -jar vs java-jar（归一化后等价）
        assertThat(AnswerPointMatcher.isPointHit(List.of("java-jar"), "入口为 java -jar app.jar")).isTrue();
        assertThat(AnswerPointMatcher.isPointHit(List.of("java -jar"), "入口为 java-jar app.jar")).isTrue();
        // 中文与数字混排空格差异
        assertThat(AnswerPointMatcher.isPointHit(List.of("120台"), "带机量 120 台")).isTrue();
    }

    @Test
    void 逐要点计分与要点召回计算() {
        List<List<String>> points = List.of(
                List.of("1450克"),   // 命中
                List.of("46分钟"),   // 命中
                List.of("抗风等级6级")); // 未命中
        List<Boolean> hits = AnswerPointMatcher.scorePoints(
                points, "HF-H9 空机重量1450克，最大续航46分钟。");
        assertThat(hits).containsExactly(true, true, false);
        assertThat(AnswerPointMatcher.pointRecall(hits)).isEqualTo(2.0 / 3.0);
    }

    @Test
    void 边界输入_空回答空变体不误计分() {
        // 空回答不命中任何要点
        assertThat(AnswerPointMatcher.isPointHit(List.of("四层"), "")).isFalse();
        assertThat(AnswerPointMatcher.isPointHit(List.of("四层"), null)).isFalse();
        // keywords 空/含空白项 = 不命中（防空标注作弊）
        assertThat(AnswerPointMatcher.isPointHit(List.of(), "任意回答")).isFalse();
        assertThat(AnswerPointMatcher.isPointHit(null, "任意回答")).isFalse();
        assertThat(AnswerPointMatcher.isPointHit(List.of("  ", ""), "任意回答")).isFalse();
        // 零要点 recall = 0（防除零）
        assertThat(AnswerPointMatcher.pointRecall(List.of())).isEqualTo(0.0);
    }
}
