package tools;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;

/**
 * Records diagnostics on the current OpenTelemetry span instead of a log file.
 * Request spans are created by the Quarkus REST instrumentation, ORM and service
 * methods add child spans via {@code @WithSpan}; this class enriches whichever
 * span is active. Without an active span (OTel disabled, background thread
 * outside a span) every call is a no-op.
 *
 * <p>Key/value arguments are passed as alternating pairs:
 * {@code Telemetry.warn("Quota exceeded", "user.id", id, "quota.limit", 50)}.
 * Null values are skipped.
 */
public final class Telemetry {

    /** Longer string values (e.g. upstream error bodies) are cut to keep spans small. */
    private static final int MAX_STRING_LENGTH = 2048;

    private Telemetry() {
        // utility class
    }

    /** Set an attribute on the current span. Null values are ignored. */
    public static void attr(String key, Object value) {
        Span span = Span.current();
        if (value == null || !span.isRecording()) return;
        switch (value) {
            case Long l -> span.setAttribute(key, l);
            case Integer i -> span.setAttribute(key, i.longValue());
            case Boolean b -> span.setAttribute(key, b);
            case Double d -> span.setAttribute(key, d);
            default -> span.setAttribute(key, truncate(String.valueOf(value)));
        }
    }

    /** Set several attributes on the current span. */
    public static void attrs(Object... keyValues) {
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            attr(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
    }

    /** Add a named event (a point in time inside the span) with attributes. */
    public static void event(String name, Object... keyValues) {
        Span span = Span.current();
        if (!span.isRecording()) return;
        span.addEvent(name, toAttributes(keyValues));
    }

    private static final org.jboss.logging.Logger SECURITY_LOG = org.jboss.logging.Logger.getLogger("security");

    /**
     * Security events (those tagged {@code security.event}: rate limits, rejected CSRF checks, blocked
     * accounts, token reuse, ...) are also written to the console, so they are not lost when the
     * OpenTelemetry export is disabled or down.
     */
    private static void logSecurityEvent(String message, Object[] keyValues) {
        if (keyValues == null) return;
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            if ("security.event".equals(keyValues[i])) {
                if (!withinConsoleBudget(String.valueOf(keyValues[i + 1]))) return;
                StringBuilder line = new StringBuilder("SECURITY event=").append(AuditLogger.oneLine(keyValues[i + 1]))
                        .append(" message=").append(AuditLogger.oneLine(message));
                for (int j = 0; j + 1 < keyValues.length; j += 2) {
                    if (j != i) line.append(' ').append(AuditLogger.oneLine(keyValues[j])).append('=')
                            .append(AuditLogger.oneLine(keyValues[j + 1]));
                }
                SECURITY_LOG.info(line.toString());
                return;
            }
        }
    }

    private static final int CONSOLE_EVENTS_PER_MINUTE = 30;
    private static final java.util.concurrent.ConcurrentHashMap<String, long[]> CONSOLE_BUDGET =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * A flood of one kind of event (a client hammering a rate limit) must not flood the console
     * log: after {@value #CONSOLE_EVENTS_PER_MINUTE} lines of one event type per minute the rest is
     * summarised once when the next minute starts. The span events are not limited.
     */
    private static boolean withinConsoleBudget(String event) {
        long minute = System.currentTimeMillis() / 60_000L;
        long[] state = CONSOLE_BUDGET.computeIfAbsent(event, k -> new long[] { minute, 0 });
        synchronized (state) {
            if (state[0] != minute) {
                if (state[1] > CONSOLE_EVENTS_PER_MINUTE) {
                    SECURITY_LOG.infof("SECURITY event=%s suppressed=%d (previous minute)", AuditLogger.oneLine(event),
                            state[1] - CONSOLE_EVENTS_PER_MINUTE);
                }
                state[0] = minute;
                state[1] = 0;
            }
            return ++state[1] <= CONSOLE_EVENTS_PER_MINUTE;
        }
    }

    /** Something unexpected but handled: recorded as a {@code warning} event. */
    public static void warn(String message, Object... keyValues) {
        logSecurityEvent(message, keyValues);
        Span span = Span.current();
        if (!span.isRecording()) return;
        span.addEvent("warning", toAttributes(keyValues).toBuilder()
                .put("message", message)
                .build());
    }

    /** A handled exception that did not fail the operation. */
    public static void warn(String message, Throwable error, Object... keyValues) {
        logSecurityEvent(message, keyValues);
        Span span = Span.current();
        if (!span.isRecording()) return;
        span.recordException(error, toAttributes(keyValues).toBuilder()
                .put("message", message)
                .put("severity", "warning")
                .build());
    }

    /** A failure: recorded as an error event and marks the span as failed. */
    public static void error(String message, Object... keyValues) {
        Span span = Span.current();
        if (!span.isRecording()) return;
        span.addEvent("error", toAttributes(keyValues).toBuilder()
                .put("message", message)
                .build());
        span.setStatus(StatusCode.ERROR, message);
    }

    /** A failure with its exception: records the stack trace and marks the span as failed. */
    public static void error(String message, Throwable error, Object... keyValues) {
        Span span = Span.current();
        if (!span.isRecording()) return;
        span.recordException(error, toAttributes(keyValues).toBuilder()
                .put("message", message)
                .put("severity", "error")
                .build());
        span.setStatus(StatusCode.ERROR, message);
    }

    static Attributes toAttributes(Object... keyValues) {
        if (keyValues == null || keyValues.length == 0) return Attributes.empty();
        AttributesBuilder builder = Attributes.builder();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            String key = String.valueOf(keyValues[i]);
            switch (keyValues[i + 1]) {
                case null -> { }
                case Long l -> builder.put(key, l);
                case Integer n -> builder.put(key, n.longValue());
                case Boolean b -> builder.put(key, b);
                case Double d -> builder.put(key, d);
                case Object o -> builder.put(key, truncate(String.valueOf(o)));
            }
        }
        return builder.build();
    }

    private static String truncate(String value) {
        return value.length() <= MAX_STRING_LENGTH ? value : value.substring(0, MAX_STRING_LENGTH) + "…";
    }
}
