package com.aies.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 接口参数字段级解密标记（S-08 传输数据安全校验）。
 *
 * <p>标在 DTO 的 String 字段上（可标多个）：请求体反序列化后、Bean Validation 校验前，
 * 由 {@link DecryptRequestBodyAdvice} 用 {@link PayloadCipher} 解密并回填原字段，
 * 因此 {@code @Pattern}、{@code @Size} 等校验规则拿到的始终是解密后的明文。</p>
 *
 * <p>例：手机号字段标 {@code @DecryptField} 后，客户端传 {@code v1:...} 密文，
 * 服务端先解密成 11 位号码，再由 {@code @Pattern} 判断格式是否合法。</p>
 */
@Documented
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
public @interface DecryptField {
}
