package com.aies.config;

import com.aies.security.SecretBox;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** 加载配置后，仅解析指定敏感属性。主密钥由进程环境单独注入。 */
public class EncryptedProperties implements EnvironmentPostProcessor {
    private static final Set<String> KEYS = Set.of("spring.datasource.password", "spring.data.redis.password",
            "spring.mail.password", "jwt.secret", "ai.config-secret", "filestorage.secret-key",
            "llm.deepseek.api-key", "llm.claude.api-key");
    private static final String PREFIX = "ENC(v1:";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        load(environment, System.getenv("AIES_CONFIG_MASTER_KEY"));
    }

    void load(ConfigurableEnvironment environment, String key) {
        Map<String, Object> values = new HashMap<>();
        for (String name : KEYS) {
            String value = environment.getProperty(name);
            if (value != null && !value.isBlank() && !value.startsWith("ENC(")
                    && environment.getProperty("aies.require-encrypted-config", Boolean.class, false)) {
                throw new IllegalStateException("敏感配置必须加密 " + name);
            }
            if (value != null && value.startsWith("ENC(")) {
                if (key == null || !value.startsWith(PREFIX) || !value.endsWith(")")) {
                    throw new IllegalStateException("缺少配置主密钥或格式错误 " + name);
                }
                try {
                    byte[] raw = SecretBox.open(key, name, value.substring(PREFIX.length(), value.length() - 1));
                    values.put(name, new String(raw, StandardCharsets.UTF_8));
                } catch (IllegalArgumentException ex) {
                    throw new IllegalStateException("配置解密失败 " + name);
                }
            }
        }
        if (!values.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource("aiesDecrypted", values));
        }
    }
}
