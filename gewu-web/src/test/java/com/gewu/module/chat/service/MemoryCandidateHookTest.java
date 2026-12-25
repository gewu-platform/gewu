package com.gewu.module.chat.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MA2 候选粗筛单测（V2.23.0）：偏好/约定/决策关键词分类 + 非候选返回 null + AI 输出不进候选（结构性）。
 */
class MemoryCandidateHookTest {

    @Test
    void preferenceSignals() {
        assertThat(MemoryCandidateHook.classify("我喜欢简洁的回复")).isEqualTo("preference");
        assertThat(MemoryCandidateHook.classify("以后都用中文回答")).isEqualTo("preference");
        assertThat(MemoryCandidateHook.classify("记住这个设置")).isEqualTo("preference");
        assertThat(MemoryCandidateHook.classify("I prefer dark mode")).isEqualTo("preference");
    }

    @Test
    void decisionSignals() {
        assertThat(MemoryCandidateHook.classify("项目约定 commit 用中文")).isEqualTo("decision");
        assertThat(MemoryCandidateHook.classify("代码必须经过两轮复核")).isEqualTo("decision");
        assertThat(MemoryCandidateHook.classify("不要自动提交")).isEqualTo("decision");
        assertThat(MemoryCandidateHook.classify("我们决定用 PostgreSQL")).isEqualTo("decision");
    }

    @Test
    void nonCandidateReturnsNull() {
        assertThat(MemoryCandidateHook.classify("今天天气怎么样")).isNull();
        assertThat(MemoryCandidateHook.classify("帮我算一下 1+1")).isNull();
    }

    @Test
    void classifyIsStaticPureFunction() {
        // 固定规则：无状态可静态调用（fixed checks, model judgment inside them）
        assertThat(MemoryCandidateHook.classify("")).isNull();
        assertThat(MemoryCandidateHook.classify(null)).isNull();
    }
}
