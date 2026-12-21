package com.aies.security;

import java.nio.charset.StandardCharsets;

/** 联系方式密文与历史明文兼容。仅在完成列扩容后注入独立密钥。 */
public final class ContactCipher {
    private static final String PREFIX = "AIES:v1:";
    private static final String KEY = System.getenv("AIES_CONTACT_KEY");

    private ContactCipher() {
    }

    public static String encode(String column, String value) {
        return encode(column, value, KEY);
    }

    static String encode(String column, String value, String key) {
        if (value == null || key == null) {
            return value;
        }
        return PREFIX + SecretBox.seal(key, "sys_user." + column, value.getBytes(StandardCharsets.UTF_8));
    }

    public static String decode(String column, String value) {
        return decode(column, value, KEY);
    }

    static String decode(String column, String value, String key) {
        if (value == null || !value.startsWith(PREFIX)) {
            return value;
        }
        if (key == null) {
            throw new IllegalStateException("未配置联系方式密钥");
        }
        byte[] bytes = SecretBox.open(key, "sys_user." + column, value.substring(PREFIX.length()));
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
