package com.gewu.module.evals.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * V2.12.0 R1 T1.1：期望命中锚定项。
 *
 * <p>断言锚定规则（复核修正）：以「文档名 + chunk 内容摘要（SHA-256 前 16 位）」表达，
 * <b>禁止使用 chunkId</b>——新库迁移重放后 chunk 主键不稳定，文档名与内容摘要才是稳定锚点。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class EvalExpectation {

    /** 期望命中的语料文档名（与上传文件名一致） */
    private String docName;

    /** chunk 内容 SHA-256 摘要前 16 位（UTF-8） */
    private String contentDigest;
}
