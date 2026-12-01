package io.github.vedmider.dylext.application;

import java.util.Map;
import java.util.concurrent.Callable;
import org.slf4j.MDC;

/** Carries the submitting thread's log context (traceId/requestId) into pooled and background tasks. */
public final class Mdc {

    private Mdc() {}

    public static Runnable wrap(Runnable task) {
        Map<String, String> ctx = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> prev = MDC.getCopyOfContextMap();
            set(ctx);
            try {
                task.run();
            } finally {
                set(prev);
            }
        };
    }

    public static <T> Callable<T> wrap(Callable<T> task) {
        Map<String, String> ctx = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> prev = MDC.getCopyOfContextMap();
            set(ctx);
            try {
                return task.call();
            } finally {
                set(prev);
            }
        };
    }

    private static void set(Map<String, String> ctx) {
        if (ctx == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(ctx);
        }
    }
}
