package com.aies.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * 请求级链路标识（P1）：为每个请求生成/透传 X-Request-Id 并写入 MDC。
 *
 * <p>日志 pattern 中的 %X{traceId} 由本过滤器提供，使同一次请求的 controller、
 * service、异步回调日志可以串联检索。调用方传入合法请求号时沿用，便于跨系统排查；
 * 响应头回写该编号，前端/网关可据此上报问题。同时记录 /api 下超过 1 秒的慢请求。</p>
 *
 * <p>过滤器优先级设为最高，确保 Spring Security 的认证失败日志也带 traceId。</p>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestTraceFilter extends OncePerRequestFilter {

    /** MDC 键名，与 logback pattern 的 %X{traceId} 对应 */
    public static final String TRACE_ID = "traceId";

    /** 请求号请求头/响应头 */
    public static final String HEADER = "X-Request-Id";

    /** 慢请求阈值（毫秒） */
    private static final long SLOW_THRESHOLD_MS = 1000L;

    /** 外部请求号合法长度与字符集上限，防止超长/异常字符污染日志 */
    private static final int MAX_TRACE_LENGTH = 64;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String traceId = resolveTraceId(request.getHeader(HEADER));
        MDC.put(TRACE_ID, traceId);
        response.setHeader(HEADER, traceId);
        long start = System.currentTimeMillis();
        try {
            filterChain.doFilter(request, response);
        } finally {
            long cost = System.currentTimeMillis() - start;
            if (cost >= SLOW_THRESHOLD_MS && isApiRequest(request.getRequestURI())) {
                log.warn("慢请求: {} {} {}ms status={}", request.getMethod(),
                        request.getRequestURI(), cost, response.getStatus());
            }
            if (isApiRequest(request.getRequestURI())) {
                log.info("HTTP {} {} status={} elapsedMs={}", request.getMethod(), request.getRequestURI(),
                        response.getStatus(), cost);
            }
            MDC.remove(TRACE_ID);
        }
    }

    /** 沿用调用方请求号（合法时），否则生成 32 位无横线 UUID */
    private String resolveTraceId(String header) {
        if (header != null) {
            String trimmed = header.trim();
            if (!trimmed.isEmpty() && trimmed.length() <= MAX_TRACE_LENGTH
                    && trimmed.matches("[A-Za-z0-9._-]+")) {
                return trimmed;
            }
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    private boolean isApiRequest(String uri) {
        return uri != null && (uri.equals("/api") || uri.startsWith("/api/"));
    }
}
