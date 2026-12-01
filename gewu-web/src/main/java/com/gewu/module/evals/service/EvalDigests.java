package com.gewu.module.evals.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * V2.12.0 R1 T1.1：chunk 内容摘要工具。
 *
 * <p>断言锚定用「文档名 + 内容摘要前 16 位」表达，摘要 = SHA-256(UTF-8) 前 16 个 hex 字符。
 * 禁止 chunkId 锚定（新库迁移重放后主键不稳定）。</p>
 */
public final class EvalDigests {

    private EvalDigests() {
    }

    /** SHA-256 前 16 位 hex（小写）。null/空内容按空串处理。 */
    public static String sha256Prefix16(String content) {
        String text = content == null ? "" : content;
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
        byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest).substring(0, 16);
    }
}
