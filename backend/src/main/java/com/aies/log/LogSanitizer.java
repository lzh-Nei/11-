package com.aies.log;

import java.util.regex.Pattern;

/**
 * 日志敏感信息脱敏工具（P1）：手机号、邮箱、口令类键值、Bearer 令牌统一打码。
 *
 * <p>用于审计明细等可能包含用户资料的落库/输出场景，避免明文手机号、邮箱与
 * 令牌扩散。仅做文本替换，不改变原始业务数据。</p>
 */
public final class LogSanitizer {

    /** 手机号：保留前 3 位与后 4 位 */
    private static final Pattern PHONE = Pattern.compile("(1[3-9]\\d)\\d{4}(\\d{4})");

    /** 邮箱：保留前 1-2 位本地名与完整域名 */
    private static final Pattern EMAIL =
            Pattern.compile("([A-Za-z0-9._%+-]{1,2})[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+)");

    /** 口令/令牌类键值：password、token、secret、apiKey、authorization 等 */
    private static final Pattern SECRET_FIELD = Pattern.compile(
            "(?i)(\"?(?:password|passwd|pwd|accessToken|refreshToken|token|secret"
                    + "|api[_-]?key|authorization)\"?\\s*[:=]\\s*\"?)[^\",}\\s]+");

    /** HTTP Authorization 头中的 Bearer 令牌 */
    private static final Pattern BEARER = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._-]+");

    private static final Pattern QUOTED = Pattern.compile(
            "(?i)(\"(?:password|passwd|pwd|accessToken|refreshToken|token|secret|api[_-]?key|authorization)\""
                    + "\\s*:\\s*\")(?:[^\"\\\\]++|\\\\.)*+\"");

    private LogSanitizer() {
    }

    /**
     * 对文本中的敏感信息打码；入参为空时原样返回。
     *
     * @param text 原始文本
     * @return 脱敏后的文本
     */
    public static String sanitize(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String sanitized = QUOTED.matcher(text).replaceAll("$1***\"");
        sanitized = BEARER.matcher(sanitized).replaceAll("$1***");
        sanitized = SECRET_FIELD.matcher(sanitized).replaceAll("$1***");
        sanitized = EMAIL.matcher(sanitized).replaceAll("$1***@$2");
        return PHONE.matcher(sanitized).replaceAll("$1****$2");
    }
}
