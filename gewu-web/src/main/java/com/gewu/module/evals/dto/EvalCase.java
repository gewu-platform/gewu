package com.gewu.module.evals.dto;

import lombok.Data;

import java.util.List;

/**
 * V2.12.0 R1 T1.1：单条检索评测用例。
 */
@Data
public class EvalCase {

    /** 用例 ID（如 proper-noun-01） */
    private String id;

    /** 场景类别：proper-noun / model / code / semantic */
    private String category;

    /** 检索 query */
    private String query;

    /** 检索条数 */
    private int topK = 4;

    /** 期望命中（文档名 + 内容摘要锚定，禁用 chunkId） */
    private List<EvalExpectation> expect;
}
