package com.mealmind.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.mealmind.telemetry.Tracing;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Owns the trace exporter for one Input of an evaluation session, ported from the KUMA course template's
 * {@code EvalTrace} (Jackson instead of {@code org.json}, no log bridge because MealMind records its model calls
 * itself).
 *
 * <p>The settings come only from the Input's {@code otlp} object; the runner removes {@code OTEL_*} variables from
 * the Java process. The settings check is as strict as the template's: the endpoint must be text, the protocol
 * {@code http/protobuf} and the headers {@code Authorization=Bearer <token>}. The token is used only as the
 * exporter's header and registered with {@link Tracing} as a secret, so it is redacted from any recorded text. No
 * setting value is ever printed or logged.
 *
 * <p>Every exported batch is remembered; {@link #delivered()} flushes and is true only when at least one export
 * happened and every export of this Input succeeded (the template's {@code requireDelivered} check).
 */
final class EvalTrace implements AutoCloseable {

    static final String ENDPOINT = "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT";
    static final String PROTOCOL = "OTEL_EXPORTER_OTLP_TRACES_PROTOCOL";
    static final String HEADERS = "OTEL_EXPORTER_OTLP_TRACES_HEADERS";

    private static final String HEADER_PREFIX = "Authorization=";
    private static final String BEARER = "Bearer ";
    private static final long WAIT_SECONDS = 4;

    /** The checked settings of one Input; {@link #toString} never shows the token. */
    record Settings(String endpoint, String token) {
        Settings {
            Objects.requireNonNull(endpoint, "endpoint");
            Objects.requireNonNull(token, "token");
        }

        @Override
        public String toString() {
            return "Settings[endpoint set, token set]";
        }
    }

    private final CheckedExporter exporter;
    private final SdkTracerProvider provider;
    private final String token;

    EvalTrace(SpanExporter delegate, String token) {
        this.exporter = new CheckedExporter(Objects.requireNonNull(delegate, "delegate"));
        this.token = token;
        this.provider = SdkTracerProvider.builder()
                .setResource(Resource.getDefault().merge(Resource.create(Attributes.of(
                        AttributeKey.stringKey("service.name"), "mealmind"))))
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
    }

    /**
     * Checks an Input's {@code otlp} object.
     *
     * @param otlp the object (may be null or malformed)
     * @return the settings, or empty if they are missing or not the course runner's settings
     */
    static Optional<Settings> settings(JsonNode otlp) {
        if (otlp == null || !otlp.isObject()) {
            return Optional.empty();
        }
        JsonNode endpoint = otlp.get(ENDPOINT);
        JsonNode protocol = otlp.get(PROTOCOL);
        JsonNode headers = otlp.get(HEADERS);
        if (endpoint == null || !endpoint.isTextual() || endpoint.asText().isBlank()
                || protocol == null || !protocol.isTextual() || !protocol.asText().equals("http/protobuf")
                || headers == null || !headers.isTextual() || !headers.asText().startsWith(HEADER_PREFIX + BEARER)) {
            return Optional.empty();
        }
        String token = headers.asText().substring((HEADER_PREFIX + BEARER).length()).strip();
        if (token.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Settings(endpoint.asText().strip(), token));
    }

    /** The real exporter: OTLP over HTTP (protobuf) with the JDK HTTP client, a 3-second timeout per export. */
    static SpanExporter otlpExporter(Settings settings) {
        return OtlpHttpSpanExporter.builder()
                .setEndpoint(settings.endpoint())
                .addHeader("Authorization", BEARER + settings.token())
                .setTimeout(Duration.ofSeconds(3))
                .build();
    }

    /**
     * Creates the trace of one Input.
     *
     * @param settings the checked settings
     * @param exporters makes the exporter (the OTLP exporter, or an in-memory one in tests)
     * @return the trace
     */
    static EvalTrace create(Settings settings, Function<Settings, SpanExporter> exporters) {
        return new EvalTrace(exporters.apply(settings), settings.token());
    }

    /** The tracer of this Input's spans. */
    Tracer tracer() {
        return provider.get(Tracing.SCOPE);
    }

    /** The secret values to redact from recorded text while this Input runs. */
    List<String> secrets() {
        return token == null ? List.of() : List.of(token, BEARER + token);
    }

    /**
     * Flushes and checks delivery: true only if at least one export happened and all of this Input's exports
     * succeeded within the wait. Never throws.
     */
    boolean delivered() {
        try {
            boolean flushed = provider.forceFlush().join(WAIT_SECONDS, TimeUnit.SECONDS).isSuccess();
            return flushed && !exporter.exports.isEmpty()
                    && CompletableResultCode.ofAll(exporter.exports).join(WAIT_SECONDS, TimeUnit.SECONDS).isSuccess();
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public void close() {
        try {
            provider.shutdown().join(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (RuntimeException ignored) {
            // Closing must never break the answer.
        }
    }

    /** Remembers the result of every export so delivery can be checked. */
    private static final class CheckedExporter implements SpanExporter {
        private final SpanExporter delegate;
        private final Collection<CompletableResultCode> exports = new ConcurrentLinkedQueue<>();

        CheckedExporter(SpanExporter delegate) {
            this.delegate = delegate;
        }

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            CompletableResultCode result;
            try {
                result = delegate.export(spans);
            } catch (RuntimeException e) {
                result = CompletableResultCode.ofFailure();
            }
            exports.add(result);
            return result;
        }

        @Override
        public CompletableResultCode flush() {
            return delegate.flush();
        }

        @Override
        public CompletableResultCode shutdown() {
            return delegate.shutdown();
        }
    }
}
