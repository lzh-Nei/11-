package com.aies.service;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 入口参数中的 LoginPrincipal 确定操作人，不序列化请求体。
 * @author Codex
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface OperationLog {
    String value();
    String module() default "system";
    String target() default "";
}
