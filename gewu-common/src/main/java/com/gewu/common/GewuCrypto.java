package com.gewu.common;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM 加密工具（T3 模型配置中心专用，纯 JDK 零依赖）
 *
 * <p>密文格式：{@code v1:{base64(iv)}:{base64(ciphertext+tag)}}，每次加密随机 IV。</p>
 *
 * <p>密钥来源：环境变量 {@code GEWU_ENCRYPT_KEY}（支持 openssl rand -base64 48 输出或任意口令字符串，
 * SHA-256 归一为 32 字节 AES 密钥）。未配置时：开发环境回退固定开发密钥并打强告警；
 * 生产环境（prod profile）直接抛异常拒绝服务（fail-fast，P0/sec-03）——
 * 生产环境必须在<strong>首次启动前</strong>配置，否则已加密数据无法解密（密钥丢失风险见 PRD §安全）。</p>
 */
public final class GewuCrypto {

    private static final String PREFIX = "v1:";
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String ENV_KEY = "GEWU_ENCRYPT_KEY";
    private static final String DEV_FALLBACK = "gewu-dev-encrypt-key-do-not-use-in-prod";
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * P0/sec-03：生产环境判定——GEWU_PROFILE=prod（或 SPRING_PROFILES_ACTIVE 含 prod）时，
     * 未配置 GEWU_ENCRYPT_KEY 直接拒绝加解密（fail-fast），不再静默回退开发密钥。
     */
    private static boolean isProdProfile() {
        String profile = System.getenv("GEWU_PROFILE");
        if (profile == null || profile.isBlank()) {
            profile = System.getenv("SPRING_PROFILES_ACTIVE");
        }
        return profile != null && profile.toLowerCase().contains("prod");
    }

    private static IllegalStateException prodKeyMissing() {
        return new IllegalStateException(
                "GEWU_ENCRYPT_KEY 未配置：生产环境（prod profile）禁止回退开发密钥。"
                        + "请用 `openssl rand -base64 48` 生成并通过 .env / compose 注入后重启。"
                        + "若该库中已有用开发密钥加密的历史数据，需在模型设置页重新保存各 API Key。");
    }

    private GewuCrypto() {
    }

    /**
     * 加密明文，返回 v1:iv:ct 密文格式
     */
    public static String encrypt(String plainText) {
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, resolveKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            return PREFIX
                    + Base64.getEncoder().encodeToString(iv) + ":"
                    + Base64.getEncoder().encodeToString(ct);
        } catch (Exception e) {
            throw new IllegalStateException("GEWU 加密失败", e);
        }
    }

    /**
     * 解密 v1: 格式密文；密钥不一致或密文损坏时抛出带明确引导的异常
     */
    public static String decrypt(String stored) {
        if (stored == null || !stored.startsWith(PREFIX)) {
            throw new IllegalStateException("密文格式非法（缺少 v1: 前缀），可能为历史明文数据");
        }
        try {
            String[] parts = stored.substring(PREFIX.length()).split(":");
            byte[] iv = Base64.getDecoder().decode(parts[0]);
            byte[] ct = Base64.getDecoder().decode(parts[1]);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, resolveKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "解密失败：GEWU_ENCRYPT_KEY 与加密时不一致，或密文已损坏。"
                            + "如密钥已丢失，请在模型设置页重新保存各服务的 API Key", e);
        }
    }

    /**
     * 判断存储串是否为本工具的密文格式
     */
    public static boolean isEncrypted(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }

    /**
     * 密钥归一：GEWU_ENCRYPT_KEY（Base64 字节或任意口令）→ SHA-256 → 32 字节 AES 密钥；
     * 未配置时回退固定开发密钥（仅限本机开发）。
     */
    private static SecretKey resolveKey() {
        String raw = System.getenv(ENV_KEY);
        String material;
        if (raw == null || raw.isBlank()) {
            // P0/sec-03：生产 fail-fast，开发环境保留回退但打强告警
            if (isProdProfile()) {
                throw prodKeyMissing();
            }
            System.err.println("[GEWU-CRYPTO][WARN] GEWU_ENCRYPT_KEY 未配置，正在使用内置开发密钥"
                    + "——密钥等同公开，仅限本机开发，严禁生产使用！");
            material = DEV_FALLBACK;
        } else {
            material = raw.trim();
        }
        byte[] seed;
        try {
            seed = Base64.getDecoder().decode(material);
        } catch (IllegalArgumentException e) {
            seed = material.getBytes(StandardCharsets.UTF_8);
        }
        try {
            byte[] key = MessageDigest.getInstance("SHA-256").digest(seed);
            return new SecretKeySpec(key, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("GEWU 密钥派生失败", e);
        }
    }
}
