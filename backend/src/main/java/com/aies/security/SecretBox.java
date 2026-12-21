package com.aies.security;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/** AES-256-GCM，编码顺序为随机 IV、密文、认证标签。 */
public final class SecretBox {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;

    private SecretBox() {
    }

    public static String generateKey() {
        return Base64.getEncoder().encodeToString(random(KEY_BYTES));
    }

    private static byte[] random(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    public static String seal(String key, String context, byte[] data) {
        byte[] iv = random(IV_BYTES);
        byte[] encrypted = apply(Cipher.ENCRYPT_MODE, key, context, iv, data, 0);
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + encrypted.length)
                .put(iv).put(encrypted).array());
    }

    public static byte[] open(String key, String context, String encoded) {
        ByteBuffer buffer = ByteBuffer.wrap(Base64.getDecoder().decode(encoded));
        if (buffer.remaining() < IV_BYTES + TAG_BITS / Byte.SIZE) {
            throw new IllegalArgumentException("密文长度无效");
        }
        byte[] iv = new byte[IV_BYTES];
        buffer.get(iv);
        return apply(Cipher.DECRYPT_MODE, key, context, iv, buffer.array(), IV_BYTES);
    }

    private static byte[] apply(int mode, String key, String context, byte[] iv, byte[] data, int offset) {
        byte[] raw = Base64.getDecoder().decode(key);
        if (raw.length != KEY_BYTES) {
            throw new IllegalArgumentException("需要 256 位密钥");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(raw, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(data, offset, data.length - offset);
        } catch (GeneralSecurityException ex) {
            throw new IllegalArgumentException("数据认证失败", ex);
        }
    }
}
