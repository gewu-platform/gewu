package com.gewu.module.evals.dto;

import lombok.Data;

import java.util.List;

/**
 * V2.12.0 R4 T4.1：回答质量黄金集文件根结构（database/evals/cases/answer-golden.json）。
 */
@Data
public class AnswerCaseFile {

    private int version;

    private String name;

    private String description;

    /** 评分规则说明（随文件自描述，报告可引用） */
    private String scoringRule;

    private String corpusDir;

    private List<AnswerGoldenCase> cases;
}
