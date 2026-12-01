package com.aies.config;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** 请求链路号：MDC 注入与清理、响应头回写、外部请求号透传与非法值兜底。 */
class RequestTraceFilterTest {

    private final RequestTraceFilter filter = new RequestTraceFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void injectsTraceIdIntoMdcAndResponse() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/tasks");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> inChain = new AtomicReference<>();
        FilterChain chain = (req, res) -> inChain.set(MDC.get(RequestTraceFilter.TRACE_ID));

        filter.doFilter(request, response, chain);

        assertThat(inChain.get()).isNotBlank().hasSize(32);
        assertThat(response.getHeader(RequestTraceFilter.HEADER)).isEqualTo(inChain.get());
        assertThat(MDC.get(RequestTraceFilter.TRACE_ID)).isNull();
    }

    @Test
    void reusesValidClientTraceId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/tasks");
        request.addHeader(RequestTraceFilter.HEADER, "abc-123");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
        });

        assertThat(response.getHeader(RequestTraceFilter.HEADER)).isEqualTo("abc-123");
    }

    @Test
    void replacesIllegalClientTraceId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/tasks");
        request.addHeader(RequestTraceFilter.HEADER, "bad id with spaces");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
        });

        assertThat(response.getHeader(RequestTraceFilter.HEADER)).hasSize(32);
    }
}
