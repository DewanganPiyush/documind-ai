package com.documind.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request a short random {@code traceId}, so a user can quote it and we can find the matching log
 * lines.
 *
 * <p>The ID is stored in three places:
 * <ul>
 *   <li>a <b>request attribute</b> ({@link #TRACE_ID_ATTRIBUTE}): the source used for error responses. It lives
 *       as long as the request, including a later ERROR dispatch to {@code /error};</li>
 *   <li>the logging <b>MDC</b> ({@link #MDC_KEY}): only for log lines; removed when the request leaves this
 *       filter;</li>
 *   <li>the <b>{@code X-Trace-Id}</b> response header.</li>
 * </ul>
 *
 * <p>Runs before Spring Security, so security errors carry the ID too. It keeps {@link OncePerRequestFilter}'s
 * default of skipping ERROR dispatches, so an error dispatch never generates a second ID. Incoming
 * {@code X-Trace-Id} headers are ignored: the ID is always generated on the server.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String TRACE_ID_ATTRIBUTE = TraceIdFilter.class.getName() + ".traceId";
    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String MDC_KEY = "traceId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceId = newTraceId();
        request.setAttribute(TRACE_ID_ATTRIBUTE, traceId);
        response.setHeader(TRACE_ID_HEADER, traceId);
        MDC.put(MDC_KEY, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    /**
     * The trace ID of this request. If none was assigned (an error raised before this filter ran), a new one is
     * generated and stored, so header and body built later for the same request still agree.
     */
    public static String traceIdOf(HttpServletRequest request) {
        if (request.getAttribute(TRACE_ID_ATTRIBUTE) instanceof String existing) {
            return existing;
        }
        String traceId = newTraceId();
        request.setAttribute(TRACE_ID_ATTRIBUTE, traceId);
        return traceId;
    }

    /** 16 random hex characters (64 bits from a cryptographically secure random UUID). */
    static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
