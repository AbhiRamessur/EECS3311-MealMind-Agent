package com.mealmind.telemetry;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Records one tool execution as an {@code execute_tool <name>} span with the GenAI tool attributes
 * ({@code gen_ai.tool.name}, {@code gen_ai.tool.call.arguments}, {@code gen_ai.tool.call.result}).
 * With the no-op tracer (outside {@code --eval-session}) it only runs the work.
 */
public final class ToolSpans {

    /** Says whether a tool result is a failure, and gives the text to record as the result. */
    public record Outcome(boolean ok, String result) {
    }

    private ToolSpans() {
    }

    /**
     * Runs {@code work} inside a tool span.
     *
     * @param name      the tool name
     * @param arguments the arguments as JSON text (redacted and capped before recording)
     * @param work      the tool execution
     * @param outcome   turns the work's value into the recorded result
     * @param <T>       the work's value type
     * @return the work's value, unchanged
     */
    public static <T> T record(String name, String arguments, Supplier<T> work, Function<T, Outcome> outcome) {
        Span span = Tracing.tracer().spanBuilder("execute_tool " + name)
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute("gen_ai.operation.name", "execute_tool")
                .setAttribute("gen_ai.tool.name", name)
                .setAttribute("gen_ai.tool.type", "function")
                .startSpan();
        try (Scope ignored = span.makeCurrent()) {
            if (span.isRecording()) {
                span.setAttribute("gen_ai.tool.call.arguments", Tracing.record(arguments));
            }
            T value = work.get();
            if (span.isRecording()) {
                Outcome result = outcome.apply(value);
                span.setAttribute("gen_ai.tool.call.result", Tracing.record(result.result()));
                span.setStatus(result.ok() ? StatusCode.OK : StatusCode.ERROR);
            }
            return value;
        } catch (RuntimeException e) {
            span.setAttribute("error.type", e.getClass().getSimpleName());
            span.setAttribute("gen_ai.tool.call.result",
                    Tracing.record("{\"error\":\"" + e.getClass().getSimpleName() + "\"}"));
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            span.end();
        }
    }
}
