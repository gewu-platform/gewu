package com.gewu.module.evals.dto;

import lombok.Data;

import java.util.List;

/**
 * V2.12.0 R4 T4.1：回答质量黄金集单条用例。
 *
 * <p>标注格式：query + 期望要点 expectPoints[]（每要点 point 描述 + keywords 命中变体清单）。
 * 期望要点从 P0 语料可推导（referenceDoc 指向语料文档，AnswerGoldenConsistencyTest 守卫
 * 「每要点至少一个 keyword 是语料原文子串」）。</p>
 */
@Data
public class AnswerGoldenCase {

    /** 用例 ID（如 answer-proper-noun-01） */
    private String id;

    /** 场景类别：proper-noun / model / code / semantic（与检索评测同源） */
    private String category;

    /** V2.13.0 收尾 #5：语义能力覆盖 ID（rag.grounding / refusal.boundary / robustness.distractor）；空=沿用 category */
    private String capability;

    /** 提问 query */
    private String query;

    /** 期望要点来源语料文档（推导性守卫与溯源用，不参与评分） */
    private String referenceDoc;

    /** 期望要点清单（非空） */
    private List<AnswerExpectPoint> expectPoints;

    /** 单个期望要点：point 为人工可读描述；keywords 为命中变体（任一命中即该要点计分） */
    @Data
    public static class AnswerExpectPoint {

        /** 要点描述（报告透出未命中要点用） */
        private String point;

        /** 命中变体清单（归一化子串匹配，任一命中即计分；非空） */
        private List<String> keywords;
    }
}
