package com.gewu.module.agent.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.16.0 引证防线单测：越界引用剥离 + 门槛过滤语义。
 */
class CitationSanitizeTest {

    // ---------- 防线①：越界引用剥离 ----------

    @Test
    @DisplayName("越界 [n] 剥离：n > 证据数的引用被移除")
    void stripsOutOfRangeCitations() {
        String out = AgentService.stripOutOfRangeCitations(
                "平台支持四类数据源[1]。另有未引用内容[5]与[9]。", 3);
        assertEquals("平台支持四类数据源[1]。另有未引用内容与。", out);
    }

    @Test
    @DisplayName("界内 [n] 保留：n ≤ 证据数不动")
    void keepsInRageCitations() {
        String in = "平台支持四类数据源[1]，消息类含云雀[2][3]。";
        assertEquals(in, AgentService.stripOutOfRangeCitations(in, 3));
    }

    @Test
    @DisplayName("无证据时剥除所有 [n]（防凭空引用）")
    void stripsAllWhenNoEvidence() {
        String out = AgentService.stripOutOfRangeCitations("回答正文[1]带引用[2]", 0);
        assertEquals("回答正文带引用", out);
    }

    @Test
    @DisplayName("Markdown 链接内的 [n] 不剥（( 后缀排除，对齐渲染层语义）")
    void keepsMarkdownLinks() {
        String in = "参见 [1] 与 [文档](http://x/a[2]) 说明";
        String out = AgentService.stripOutOfRangeCitations(in, 3);
        // [1] 界内保留；链接内 [2] 因后随 ( 而不动
        assertEquals(in, out);
    }

    @Test
    @DisplayName("两位数越界 [99] 剥离、界内 [10] 保留")
    void handlesTwoDigitNumbers() {
        String out = AgentService.stripOutOfRangeCitations("甲[10]乙[99]", 10);
        assertEquals("甲[10]乙", out);
    }

    @Test
    @DisplayName("null/空文本安全")
    void nullSafe() {
        assertNull(AgentService.stripOutOfRangeCitations(null, 3));
        assertEquals("", AgentService.stripOutOfRangeCitations("", 3));
    }
}
