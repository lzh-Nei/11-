package com.aies.service;

import com.aies.security.LoginPrincipal;
import com.aies.mapper.SubmissionMapper;
import lombok.extern.slf4j.Slf4j;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 使用 Spring 原生环绕拦截器，在业务事务之外捕获失败。保留业务代码提供的精细快照。
 * @author Codex
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class OperationAuditConfig {
    private static final ThreadLocal<Scope> ACTIVE = new ThreadLocal<>();

    private static final class Scope {
        private final long start = System.nanoTime();
        private final String method;
        private boolean recorded;
        private final Map<String, Object> links = new LinkedHashMap<>();

        Scope(String method) {
            this.method = method;
        }

        long elapsed() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }
    }

    static void link(String field, Long id) {
        Scope scope = ACTIVE.get();
        if (scope != null && id != null) {
            scope.links.put(field, id);
        }
    }

    @Bean
    @Role(org.springframework.beans.factory.config.BeanDefinition.ROLE_INFRASTRUCTURE)
    public static DefaultPointcutAdvisor operationAdvisor(ObjectProvider<AdminAuditService> writer,
                                                          ObjectProvider<SubmissionMapper> submissions) {
        var advisor = new DefaultPointcutAdvisor(AnnotationMatchingPointcut.forMethodAnnotation(OperationLog.class),
                (MethodInterceptor) call -> around(call, writer, submissions));
        advisor.setOrder(1000);
        return advisor;
    }

    private static Object around(MethodInvocation call, ObjectProvider<AdminAuditService> writer,
                                 ObjectProvider<SubmissionMapper> submissions) throws Throwable {
        OperationLog operation = call.getMethod().getAnnotation(OperationLog.class);
        Scope previous = ACTIVE.get();
        Scope current = new Scope(call.getMethod().getName());
        ACTIVE.set(current);
        try {
            Object result = call.proceed();
            if (!current.recorded) {
                write(call, writer, operation, null, result, submissions);
            }
            log.info("操作成功 action={} method={} elapsedMs={}", operation.value(), current.method, current.elapsed());
            return result;
        } catch (Throwable failure) {
            log.warn("操作失败 action={} method={} elapsedMs={} exception={}", operation.value(),
                    current.method, current.elapsed(), failure.getClass().getSimpleName());
            write(call, writer, operation, failure, null, submissions);
            throw failure;
        } finally {
            if (previous == null) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(previous);
            }
        }
    }

    private static void write(MethodInvocation call, ObjectProvider<AdminAuditService> writer,
                              OperationLog operation, Throwable failure, Object result,
                              ObjectProvider<SubmissionMapper> submissions) {
        try {
            if (!operation.target().isEmpty()) {
                TeachingAudit.write(call.getArguments(), operation, result, failure, ACTIVE.get().links,
                        writer.getObject(), submissions);
                return;
            }
            LoginPrincipal actor = Arrays.stream(call.getArguments()).filter(LoginPrincipal.class::isInstance)
                    .map(LoginPrincipal.class::cast).findFirst().orElse(null);
            if (actor == null) {
                return;
            }
            var detail = new LinkedHashMap<String, Object>();
            if (failure != null) {
                detail.put("outcome", "FAILURE");
                detail.put("exception", failure.getClass().getSimpleName());
            }
            String target = call.getMethod().getName();
            if (call.getArguments().length > 0 && call.getArguments()[0] instanceof Long id) {
                target += ":" + id;
            }
            writer.getObject().record(actor, operation.module(), operation.value(), target, detail);
        } catch (RuntimeException ex) {
            log.warn("操作审计降级: {}", ex.getClass().getSimpleName());
        }
    }

    static Map<String, Object> enrich(Map<String, Object> detail) {
        var fields = new LinkedHashMap<String, Object>();
        if (detail != null) {
            fields.putAll(detail);
        }
        String trace = org.slf4j.MDC.get("traceId");
        if (trace != null) {
            fields.put("traceId", trace);
        }
        Scope scope = ACTIVE.get();
        if (scope != null) {
            scope.recorded = true;
            fields.put("method", scope.method);
            fields.put("elapsedMs", scope.elapsed());
            fields.putIfAbsent("outcome", "SUCCESS");
        }
        return fields;
    }
}
