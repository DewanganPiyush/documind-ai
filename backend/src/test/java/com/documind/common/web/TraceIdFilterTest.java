package com.documind.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.RequestDispatcher;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TraceIdFilterTest {

    private final TraceIdFilter filter = new TraceIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void attributeMdcAndHeaderHoldTheSameIdDuringTheRequest() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/documents");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Object> attributeDuring = new AtomicReference<>();
        AtomicReference<String> mdcDuring = new AtomicReference<>();
        FilterChain chain = (req, res) -> {
            attributeDuring.set(req.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE));
            mdcDuring.set(MDC.get(TraceIdFilter.MDC_KEY));
        };

        filter.doFilter(request, response, chain);

        assertThat(attributeDuring.get()).isInstanceOf(String.class);
        String traceId = (String) attributeDuring.get();
        assertThat(traceId).matches("[0-9a-f]{16}");
        assertThat(mdcDuring.get()).isEqualTo(traceId);
        assertThat(response.getHeader(TraceIdFilter.TRACE_ID_HEADER)).isEqualTo(traceId);
        // After the request: MDC cleaned up, attribute kept for a possible ERROR dispatch
        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
        assertThat(request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE)).isEqualTo(traceId);
    }

    @Test
    void mdcIsClearedEvenWhenTheChainThrows() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        FilterChain failing = (req, res) -> {
            throw new IllegalStateException("boom");
        };

        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), failing))
                .isInstanceOf(IllegalStateException.class);
        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
        assertThat(request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE)).isNotNull();
    }

    @Test
    void anErrorDispatchKeepsTheOriginalIdAndDoesNotRunTheFilterAgain() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setDispatcherType(DispatcherType.ERROR);
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/v1/users/me");
        request.setAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE, "original");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean();
        AtomicReference<String> mdcDuring = new AtomicReference<>();
        FilterChain chain = (req, res) -> {
            chainCalled.set(true);
            mdcDuring.set(MDC.get(TraceIdFilter.MDC_KEY));
        };

        filter.doFilter(request, response, chain);

        assertThat(chainCalled).isTrue();
        assertThat(request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE)).isEqualTo("original");
        assertThat(response.getHeader(TraceIdFilter.TRACE_ID_HEADER)).isNull();
        assertThat(mdcDuring.get()).isNull();
    }

    @Test
    void anIncomingTraceIdHeaderIsIgnored() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        request.addHeader(TraceIdFilter.TRACE_ID_HEADER, "attacker-chosen");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        assertThat(request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE)).isNotEqualTo("attacker-chosen");
        assertThat(response.getHeader(TraceIdFilter.TRACE_ID_HEADER)).isNotEqualTo("attacker-chosen");
    }

    @Test
    void traceIdOfGeneratesAndStoresAnIdWhenNoneWasAssigned() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");

        String first = TraceIdFilter.traceIdOf(request);

        assertThat(first).matches("[0-9a-f]{16}");
        assertThat(TraceIdFilter.traceIdOf(request)).isEqualTo(first);
    }
}
