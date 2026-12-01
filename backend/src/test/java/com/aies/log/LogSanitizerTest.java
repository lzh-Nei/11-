package com.aies.log;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 日志脱敏：手机号/邮箱/口令类字段/Bearer 令牌。 */
class LogSanitizerTest {

    @Test
    void masksPhoneAndEmail() {
        String sanitized = LogSanitizer.sanitize("联系人 13812345678，邮箱 zhangsan@example.com");

        assertThat(sanitized)
                .contains("138****5678")
                .contains("zh***@example.com")
                .doesNotContain("13812345678")
                .doesNotContain("zhangsan@example.com");
    }

    @Test
    void masksSecretFieldsAndBearerToken() {
        String sanitized = LogSanitizer.sanitize(
                "{\"password\":\"P@ssw0rd\",\"apiKey\":\"sk-123456\","
                        + "\"Authorization\":\"Bearer abc.def-ghi\"}");

        assertThat(sanitized)
                .doesNotContain("P@ssw0rd")
                .doesNotContain("sk-123456")
                .doesNotContain("abc.def-ghi");
    }

    @Test
    void keepsPlainTextAndNull() {
        assertThat(LogSanitizer.sanitize(null)).isNull();
        assertThat(LogSanitizer.sanitize("任务 3 个已关闭")).isEqualTo("任务 3 个已关闭");
    }
}
