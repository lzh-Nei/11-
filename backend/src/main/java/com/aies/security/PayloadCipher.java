package com.aies.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 接口参数传输加密的编解码器（AES-GCM，S-08）。
 *
 * <p>密文格式：{@code v1:base64(iv || ciphertext || tag)}，IV 12 字节随机、Tag 128 位，
 * 每次加密结果都不同；前缀 {@code v1:} 用于区分“已加密”与兼容期明文。</p>
 *
 * <p>密钥来自 {@code security.payload.secret}（生产用环境变量 PAYLOAD_SECRET 覆盖），
 * 与服务端存储用的 {@code ai.config-secret} 相互独立，遵守“一场景一密钥”原则：
 * 传输密钥泄露不影响已落库的 API Key 密文。</p>
 */
@Component
public class PayloadCipher {

    /** 密文前缀：判断一段字符串是否为本文类产生的密文 */
    public static final String PREFIX = "v1:";

    /** GCM 推荐的 IV 长度（字节） */
    private static final int IV_LENGTH = 12;

    /** 认证标签长度（位）：128 位即 GCM 默认强度 */
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public PayloadCipher(
            @Value("${security.payload.secret:aies-dev-payload-secret-change-me}") String secret) {
        this.key = deriveKey(secret);
    }

    /** 是否为本类密文（带 {@code v1:} 前缀）。 */
    public boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /** 明文 → 密文；空值原样返回 null，避免把空串加密成非空串。 */
    public String encrypt(String plain) {
        if (plain == null || plain.isBlank()) {
            return plain;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(encrypted, 0, payload, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("参数加密失败", e);
        }
    }

    /** 密文 → 明文；格式非法、密钥不匹配、被篡改都会在此失败。 */
    public String decrypt(String cipherText) {
        if (!isEncrypted(cipherText)) {
            throw new IllegalArgumentException("参数密文格式不支持");
        }
        try {
            byte[] payload = Base64.getDecoder().decode(cipherText.substring(PREFIX.length()));
            if (payload.length <= IV_LENGTH) {
                throw new IllegalArgumentException("参数密文长度非法");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(payload, 0, iv, 0, IV_LENGTH);
            byte[] body = new byte[payload.length - IV_LENGTH];
            System.arraycopy(payload, IV_LENGTH, body, 0, body.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(body), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalArgumentException("参数密文解密失败，请刷新页面后重试", e);
        }
    }

    /** 由任意长度口令派生 256 位 AES 密钥（SHA-256，与 ApiKeyCipher 同口径）。 */
    private SecretKeySpec deriveKey(String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("参数加密密钥初始化失败", e);
        }
    }
}
