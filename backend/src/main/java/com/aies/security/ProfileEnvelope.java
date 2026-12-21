package com.aies.security;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** 个人资料一次性密钥，绑定登录会话，双实例共享。 */
@ControllerAdvice
@RequiredArgsConstructor
public class ProfileEnvelope extends RequestBodyAdviceAdapter {
    private static final int MAX_BYTES = 4096;
    private static final Duration TTL = Duration.ofSeconds(60);
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    private String slot(String id) {
        LoginPrincipal principal = PrincipalUtils.current();
        return "aies:profile:" + principal.userId() + ":" + principal.jti() + ":" + id;
    }

    public Map<String, String> issue() {
        String id = UUID.randomUUID().toString();
        String key = SecretBox.generateKey();
        redis.opsForValue().set(slot(id), key, TTL);
        return Map.of("id", id, "key", key);
    }

    @Override
    public boolean supports(MethodParameter parameter, Type type, Class<? extends HttpMessageConverter<?>> converter) {
        return parameter.hasParameterAnnotation(EncryptedBody.class);
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage message, MethodParameter parameter, Type type,
                                           Class<? extends HttpMessageConverter<?>> converter) throws IOException {
        byte[] bytes = message.getBody().readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "资料请求过大");
        }
        byte[] plain;
        try {
            var body = mapper.readTree(bytes);
            String id = UUID.fromString(body.path("id").asText()).toString();
            String key = redis.opsForValue().getAndDelete(slot(id));
            if (key == null) {
                throw new IllegalArgumentException();
            }
            plain = SecretBox.open(key, "profile:v1:" + id, body.path("data").asText());
        } catch (IllegalArgumentException | IOException ex) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "资料密文无效或已过期，请重新提交");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(message.getHeaders());
        headers.setContentLength(plain.length);
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(plain);
            }

            @Override
            public HttpHeaders getHeaders() {
                return headers;
            }
        };
    }
}
