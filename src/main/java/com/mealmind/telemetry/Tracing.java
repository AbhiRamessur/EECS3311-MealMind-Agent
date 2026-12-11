package com.mealmind.telemetry;

import com.mealmind.llm.Redactor;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The tracer for the request being answered, plus the rules for recorded text.
 *
 * <p>Outside {@code --eval-session} nothing is ever installed, so {@link #tracer()} is the OpenTelemetry no-op
 * tracer: spans cost almost nothing, record nothing and are never exported, and the command line and GUI behave
 * exactly as before. The evaluation session installs one tracer per request with {@link #use} and removes it with
 * {@link #reset} after that request's spans are flushed.
 *
 * <p>Every string recorded on a span goes through {@link #record}: secrets are redacted with {@link Redactor} (API
 * keys, bearer tokens) and any secret values registered for the request, such as the OTLP token, in any letter case;
 * then the text is cut to {@value #MAX_CHARS} characters with a visible truncation marker.
 */
public final class Tracing {

    /** The longest string recorded on a span, in characters. */
    public static final int MAX_CHARS = 8192;

    /** The instrumentation scope name of MealMind's spans. */
    public static final String SCOPE = "com.mealmind";

    private static final Tracer NOOP = OpenTelemetry.noop().getTracer(SCOPE);

    private static volatile Tracer current = NOOP;
    private static volatile List<String> secrets = List.of();

    private Tracing() {
    }

    /** Returns the tracer of the current request, or the no-op tracer. */
    public static Tracer tracer() {
        return current;
    }

    /**
     * Installs the tracer for one request.
     *
     * @param tracer        the request's tracer
     * @param secretValues  exact values that must never appear in recorded text (blank values are ignored)
     */
    public static void use(Tracer tracer, List<String> secretValues) {
        secrets = secretValues == null ? List.of()
                : secretValues.stream().filter(s -> s != null && !s.isBlank()).toList();
        current = Objects.requireNonNull(tracer, "tracer");
    }

    /** Goes back to the no-op tracer and forgets the request's secret values. */
    public static void reset() {
        current = NOOP;
        secrets = List.of();
    }

    /**
     * Prepares text for a span attribute: redacts secrets, then cuts it to {@value #MAX_CHARS} characters.
     *
     * @param text the text (null becomes empty)
     * @return the redacted, possibly truncated text
     */
    public static String record(String text) {
        String redacted = Redactor.redact(text, null);
        for (String secret : secrets) {
            // Case-insensitive: commands may change the case of a value (item names are capitalised).
            redacted = Pattern.compile(Pattern.quote(secret), Pattern.CASE_INSENSITIVE).matcher(redacted)
                    .replaceAll("<redacted>");
        }
        return cap(redacted);
    }

    /** Cuts text to {@value #MAX_CHARS} characters and says how much was left out. */
    static String cap(String text) {
        if (text.length() <= MAX_CHARS) {
            return text;
        }
        String marker = "…[truncated, " + (text.length() - MAX_CHARS) + " more characters]";
        return text.substring(0, MAX_CHARS) + marker;
    }
}
