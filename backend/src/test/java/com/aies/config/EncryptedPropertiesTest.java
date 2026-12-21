package com.aies.config;

import com.aies.security.SecretBox;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EncryptedPropertiesTest {
    @Test
    void resolvesPlaceholderBeforeBinding() {
        String name = "spring.datasource.password";
        String key = SecretBox.generateKey();
        String wrapped = "ENC(v1:" + SecretBox.seal(key, name, "sample".getBytes(UTF_8)) + ")";
        var env = new MockEnvironment().withProperty(name, "${DEMO_VALUE}").withProperty("DEMO_VALUE", wrapped);
        new EncryptedProperties().load(env, key);
        assertEquals("sample", env.getProperty(name));
    }

    @Test
    void strictModeRequiresEncryptedValues() {
        var env = new MockEnvironment().withProperty("aies.require-encrypted-config", "true")
                .withProperty("jwt.secret", "sample");
        assertThrows(IllegalStateException.class, () -> new EncryptedProperties().load(env, null));
    }

    @Test
    void encryptedValuesRequireKeyAndCorrectContext() {
        String key = SecretBox.generateKey();
        String wrapped = "ENC(v1:" + SecretBox.seal(key, "jwt.secret", "example".getBytes(UTF_8)) + ")";
        var env = new MockEnvironment().withProperty("spring.mail.password", wrapped);
        var loader = new EncryptedProperties();
        assertThrows(IllegalStateException.class, () -> loader.load(env, null));
        assertThrows(IllegalStateException.class, () -> loader.load(env, key));
    }
}
