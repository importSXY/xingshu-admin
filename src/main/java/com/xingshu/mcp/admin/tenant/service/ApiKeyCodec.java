package com.xingshu.mcp.admin.tenant.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * API Key 生成与指纹计算。
 *
 * <p>明文格式（PRD K-3）：{@code xs_live_} + 40 位 base62 随机字符，总长 48；
 * 展示前缀取前 16 位（如 {@code xs_live_9f3c8a21}）。库中只保存 SHA-256 指纹。</p>
 */
public final class ApiKeyCodec {

    public static final String TOKEN_PREFIX = "xs_live_";

    private static final String BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";

    private static final int RANDOM_LENGTH = 40;

    /** 展示前缀长度（PRD：明文前 16 位） */
    private static final int DISPLAY_PREFIX_LENGTH = 16;

    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeyCodec() {
    }

    /**
     * 新密钥：明文、展示前缀、指纹。
     */
    public record IssuedKey(String plaintext, String prefix, String hash) {
    }

    public static IssuedKey issue() {
        StringBuilder sb = new StringBuilder(TOKEN_PREFIX.length() + RANDOM_LENGTH);
        sb.append(TOKEN_PREFIX);
        for (int i = 0; i < RANDOM_LENGTH; i++) {
            sb.append(BASE62.charAt(RANDOM.nextInt(BASE62.length())));
        }
        String plaintext = sb.toString();
        return new IssuedKey(plaintext,
                plaintext.substring(0, Math.min(DISPLAY_PREFIX_LENGTH, plaintext.length())),
                hash(plaintext));
    }

    /** SHA-256 十六进制小写；网关用同一算法比对。 */
    public static String hash(String plaintext) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }

    /** 提取明文展示前缀（用于调用明细展示），非法输入返回空串。 */
    public static String prefixOf(String plaintext) {
        if (plaintext == null || plaintext.length() < DISPLAY_PREFIX_LENGTH) {
            return "";
        }
        return plaintext.substring(0, DISPLAY_PREFIX_LENGTH);
    }
}
