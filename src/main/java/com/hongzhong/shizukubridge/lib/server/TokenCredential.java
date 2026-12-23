package com.hongzhong.shizukubridge.lib.server;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.Base64;

/**
 * 使用带盐慢哈希（PBKDF2）表示并校验桥接 Token。
 *
 * <p>持久化格式为单行：</p>
 * <pre>SBLTOKEN1$PBKDF2WithHmacSHA256$210000$&lt;saltBase64&gt;$&lt;hashBase64&gt;</pre>
 */
public final class TokenCredential {
    public static final String PREFIX = "SBLTOKEN1";
    public static final String DEFAULT_ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final int DEFAULT_ITERATIONS = 210_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final String algorithm;
    private final int iterations;
    private final byte[] salt;
    private final byte[] hash;

    private TokenCredential(String algorithm, int iterations, byte[] salt, byte[] hash) {
        this.algorithm = algorithm;
        this.iterations = iterations;
        this.salt = salt.clone();
        this.hash = hash.clone();
    }

    /**
     * 为新 Token 生成随机盐并计算慢哈希。
     */
    public static TokenCredential create(String token) {
        if (token == null || token.isEmpty()) {
            throw new IllegalArgumentException("token must not be empty");
        }
        byte[] salt = new byte[SALT_BYTES];
        SECURE_RANDOM.nextBytes(salt);
        try {
            byte[] hash = derive(token, salt, DEFAULT_ITERATIONS, DEFAULT_ALGORITHM);
            return new TokenCredential(DEFAULT_ALGORITHM, DEFAULT_ITERATIONS, salt, hash);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to hash token", e);
        }
    }

    /**
     * 解析 {@code .sbltoken} 文件中的序列化凭据。
     */
    public static TokenCredential parse(String serialized) {
        if (serialized == null) {
            throw new IllegalArgumentException("token credential is null");
        }
        String line = serialized.trim();
        String[] parts = line.split("\\$", -1);
        if (parts.length != 5 || !PREFIX.equals(parts[0])) {
            throw new IllegalArgumentException("invalid token credential format");
        }
        String algorithm = parts[1];
        int iterations;
        try {
            iterations = Integer.parseInt(parts[2]);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid token credential iterations", e);
        }
        if (iterations <= 0 || algorithm.isBlank()) {
            throw new IllegalArgumentException("invalid token credential parameters");
        }
        try {
            byte[] salt = Base64.getDecoder().decode(parts[3]);
            byte[] hash = Base64.getDecoder().decode(parts[4]);
            if (salt.length == 0 || hash.length == 0) {
                throw new IllegalArgumentException("empty token credential salt or hash");
            }
            return new TokenCredential(algorithm, iterations, salt, hash);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid token credential encoding", e);
        }
    }

    /**
     * 校验明文 Token 是否与慢哈希凭据匹配（恒定时间比较）。
     */
    public boolean verify(String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        try {
            byte[] candidate = derive(token, salt, iterations, algorithm);
            return MessageDigest.isEqual(hash, candidate);
        } catch (Exception e) {
            return false;
        }
    }

    public String serialize() {
        return PREFIX + "$" + algorithm + "$" + iterations + "$"
                + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(hash);
    }

    public String getAlgorithm() {
        return algorithm;
    }

    public int getIterations() {
        return iterations;
    }

    private static byte[] derive(String token, byte[] salt, int iterations, String algorithm)
            throws Exception {
        KeySpec spec = new PBEKeySpec(token.toCharArray(), salt, iterations, KEY_BITS);
        SecretKeyFactory factory = SecretKeyFactory.getInstance(algorithm);
        byte[] derived = factory.generateSecret(spec).getEncoded();
        // 字符串与 UTF-8 字节同时参与派生，避免空字符等边界差异
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(derived);
        digest.update(token.getBytes(StandardCharsets.UTF_8));
        return digest.digest();
    }
}
