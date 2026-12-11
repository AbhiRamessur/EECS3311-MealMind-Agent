package com.mealmind.telemetry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mealmind.llm.ChatMessage;
import com.mealmind.llm.LLMClient;
import com.mealmind.llm.LlmException;
import com.mealmind.llm.LlmRequest;
import com.mealmind.llm.LlmResponse;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * An {@link LLMClient} decorator that records every model call as a {@code chat <model>} span with the GenAI
 * attributes KUMA keeps: operation, provider, request and response model, token counts when the provider reports
 * them, and the messages in and out ({@code gen_ai.input.messages}, {@code gen_ai.output.messages}) as JSON arrays of
 * {@code {"role", "content"}} objects, the format of the course template's message bridge. Every message is passed
 * through {@link Tracing#record} (redacted, capped). The call itself, its result and its exceptions are unchanged.
 */
public final class TracingLlmClient implements LLMClient {

    /** The most messages recorded per call: the first one (the system prompt) and the latest ones. */
    static final int MAX_MESSAGES = 24;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final LLMClient delegate;

    /**
     * Wraps a client.
     *
     * @param delegate the client that makes the call
     */
    public TracingLlmClient(LLMClient delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public String providerName() {
        return delegate.providerName();
    }

    @Override
    public String modelName() {
        return delegate.modelName();
    }

    @Override
    public LlmResponse complete(LlmRequest request) throws LlmException {
        String model = modelName();
        Span span = Tracing.tracer().spanBuilder("chat " + model)
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute("gen_ai.operation.name", "chat")
                .setAttribute("gen_ai.provider.name", providerName().toLowerCase(Locale.ROOT))
                .setAttribute("gen_ai.request.model", model)
                .startSpan();
        try (Scope ignored = span.makeCurrent()) {
            if (span.isRecording()) {
                // Only attributes KUMA keeps are recorded; others are dropped with trace_attribute_not_allowlisted.
                span.setAttribute("gen_ai.input.messages", inputMessages(request.messages()));
            }
            LlmResponse response = delegate.complete(request);
            if (span.isRecording()) {
                span.setAttribute("gen_ai.response.model", response.model());
                if (response.usage().totalTokens() > 0) {
                    span.setAttribute("gen_ai.usage.input_tokens", response.usage().promptTokens());
                    span.setAttribute("gen_ai.usage.output_tokens", response.usage().completionTokens());
                }
                span.setAttribute("gen_ai.output.messages", outputMessages(response.content()));
                span.setStatus(StatusCode.OK);
            }
            return response;
        } catch (LlmException e) {
            span.setAttribute("error.type", e.getKind().name());
            span.setStatus(StatusCode.ERROR);
            throw e;
        } catch (RuntimeException e) {
            span.setAttribute("error.type", e.getClass().getSimpleName());
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            span.end();
        }
    }

    /** The request's messages as a JSON array; long conversations keep the first and the latest messages. */
    static String inputMessages(List<ChatMessage> messages) {
        List<ChatMessage> kept = messages;
        if (messages.size() > MAX_MESSAGES) {
            kept = new java.util.ArrayList<>();
            kept.add(messages.get(0));
            kept.addAll(messages.subList(messages.size() - (MAX_MESSAGES - 1), messages.size()));
        }
        ArrayNode array = JSON.createArrayNode();
        for (ChatMessage message : kept) {
            array.add(message(message.role().name().toLowerCase(Locale.ROOT), message.content()));
        }
        return array.toString();
    }

    /** The reply as a one-element JSON array with the assistant role. */
    static String outputMessages(String content) {
        return JSON.createArrayNode().add(message("assistant", content)).toString();
    }

    private static ObjectNode message(String role, String content) {
        ObjectNode node = JSON.createObjectNode();
        node.put("role", role);
        node.put("content", Tracing.record(content));
        return node;
    }
}
