package com.gewu.module.evals.dto;

import lombok.Data;

import java.util.List;

/**
 * V2.12.0 R1 T1.1：评测集文件根结构（database/evals/cases/*.json）。
 */
@Data
public class EvalCaseFile {

    private int version;

    private String name;

    private String description;

    private String anchorRule;

    private String corpusDir;

    private List<EvalCase> cases;
}
