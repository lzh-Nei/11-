package com.aies.security;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdvice;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * {@link DecryptField} 的落地实现（S-08：传输数据安全校验）。
 *
 * <p>执行时序由 Spring MVC 决定，正好满足“先解密、后校验”：
 * Jackson 反序列化请求体 → 本类 {@code afterBodyRead} 解密回填 →
 * {@code @Valid} 触发 Bean Validation 校验（拿到的是明文）。</p>
 *
 * <p>两种运行口径由 {@code security.payload.enforce} 控制：false 为兼容期（明文放行、
 * 密文解密），true 为强制加密（带注解字段传明文直接拒绝）。扫描深度上限 3 层，
 * 用 IdentityHashMap 防止对象环导致死循环。</p>
 */
@Slf4j
@RestControllerAdvice
public class DecryptRequestBodyAdvice implements RequestBodyAdvice {

    /** 递归扫描的最大层数：DTO 嵌套正常不超过 3 层 */
    private static final int MAX_DEPTH = 3;

    private final PayloadCipher cipher;
    private final boolean enforce;

    public DecryptRequestBodyAdvice(PayloadCipher cipher,
                                    @Value("${security.payload.enforce:false}") boolean enforce) {
        this.cipher = cipher;
        this.enforce = enforce;
    }

    @Override
    public boolean supports(MethodParameter methodParameter, Type targetType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        // 完整信封由 ProfileEnvelope 校验并解密，避免对明文再次执行字段解密。
        return !methodParameter.hasParameterAnnotation(EncryptedBody.class);
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage inputMessage, MethodParameter parameter,
                                           Type targetType,
                                           Class<? extends HttpMessageConverter<?>> converterType) {
        return inputMessage;
    }

    /** 反序列化完成后立刻解密，返回的对象交给后续 @Valid 校验。 */
    @Override
    public Object afterBodyRead(Object body, HttpInputMessage inputMessage, MethodParameter parameter,
                                Type targetType,
                                Class<? extends HttpMessageConverter<?>> converterType) {
        decryptDeep(body, 1, new IdentityHashMap<>());
        return body;
    }

    @Override
    public Object handleEmptyBody(Object body, HttpInputMessage inputMessage, MethodParameter parameter,
                                  Type targetType,
                                  Class<? extends HttpMessageConverter<?>> converterType) {
        return body;
    }

    /** 递归遍历集合、映射、数组与自定义对象，找出所有带 {@link DecryptField} 的字段。 */
    private void decryptDeep(Object target, int depth, Map<Object, Boolean> visited) {
        if (target == null || depth > MAX_DEPTH) {
            return;
        }
        if (visited.put(target, Boolean.TRUE) != null) {
            return;
        }
        if (target instanceof Collection<?> items) {
            for (Object item : items) {
                decryptDeep(item, depth + 1, visited);
            }
            return;
        }
        if (target instanceof Map<?, ?> entries) {
            for (Object item : entries.values()) {
                decryptDeep(item, depth + 1, visited);
            }
            return;
        }
        if (target.getClass().isArray()) {
            if (!target.getClass().getComponentType().isPrimitive()) {
                for (Object item : (Object[]) target) {
                    decryptDeep(item, depth + 1, visited);
                }
            }
            return;
        }
        // 只反射业务 DTO：JDK 内部类（ArrayList/String 等）在模块封装下不可 setAccessible，
        // 强行反射会抛 InaccessibleObjectException，因此到此为止。
        if (isJdkType(target.getClass())) {
            return;
        }
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                decryptField(target, field, depth, visited);
            }
        }
    }

    /** 单个字段：带注解的取值解密并回填，其余自定义类型继续向下递归。 */
    private void decryptField(Object target, Field field, int depth, Map<Object, Boolean> visited) {
        if (field.isSynthetic() || Modifier.isStatic(field.getModifiers()) || isJdkType(field.getDeclaringClass())) {
            return;
        }
        boolean marked = field.isAnnotationPresent(DecryptField.class);
        if (!marked && !composite(field.getType())) {
            return;
        }
        try {
            field.setAccessible(true);
            Object value = field.get(target);
            if (marked) {
                field.set(target, decryptValue(field.getName(), value));
            } else {
                decryptDeep(value, depth + 1, visited);
            }
        } catch (IllegalAccessException e) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(), "参数解析失败：" + field.getName());
        }
    }

    /** 已加密则解密；未加密时按 enforce 决定放行（兼容期）还是拒绝（强制期）。 */
    private Object decryptValue(String fieldName, Object value) {
        if (!(value instanceof String text) || text.isBlank()) {
            return value;
        }
        if (cipher.isEncrypted(text)) {
            return cipher.decrypt(text);
        }
        if (enforce) {
            throw new BusinessException(ErrorCode.PARAM_ERROR.getCode(),
                    "字段 " + fieldName + " 必须加密传输");
        }
        log.debug("字段 {} 为明文，兼容模式放行，交由校验规则判断", fieldName);
        return value;
    }

    /** 是否为 JDK 自带类型：这些类的字段受模块封装保护，反射读写会抛 InaccessibleObjectException。 */
    private boolean isJdkType(Class<?> type) {
        String name = type.getName();
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.");
    }

    /** 是否需要继续向下扫描：排除基本类型与 JDK 自带类型，但保留集合与对象数组。 */
    private boolean composite(Class<?> type) {
        if (type.isPrimitive()) {
            return false;
        }
        if (type.isArray()) {
            return !type.getComponentType().isPrimitive();
        }
        if (Collection.class.isAssignableFrom(type)) {
            return true;
        }
        return !type.getName().startsWith("java.");
    }
}
