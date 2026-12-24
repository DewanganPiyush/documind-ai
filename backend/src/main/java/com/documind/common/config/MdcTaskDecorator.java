package com.documind.common.config;

import java.util.Map;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

/**
 * Copies logging {@link MDC} entries (such as {@code traceId}) from the submitting thread to the worker thread
 * and always clears the worker's MDC in a {@code finally} block.
 *
 * <p>Intentionally does <em>not</em> copy {@code SecurityContextHolder}: background workers operate on explicit
 * database-owned document IDs and never carry request-scoped authentication objects.
 */
public class MdcTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        Map<String, String> captured = MDC.getCopyOfContextMap();
        return () -> {
            if (captured != null) {
                MDC.setContextMap(captured);
            } else {
                MDC.clear();
            }
            try {
                runnable.run();
            } finally {
                MDC.clear();
            }
        };
    }
}
