package com.mealmind.telemetry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mealmind.llm.ChatMessage;
import com.mealmind.llm.LLMClient;
import com.mealmind.llm.LlmErrorKind;
import com.mealmind.llm.LlmException;
import com.mealmind.llm.LlmRequest;
import com.mealmind.llm.LlmResponse;
import com.mealmind.llm.TokenUsage;
import com.mealmind.tools.ToolCall;
import com.mealmind.tools.ToolManager;
import com.mealmind.tools.ToolResult;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Model and tool spans, redaction and truncation, with an in-memory exporter (no network). */
class TracingTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SECRET = "otlp-token-0123456789";
    /** Fake keys in the API-key shape, built at run time so the source never contains a key-like literal. */
    private static final String FAKE_KEY_1 = "sk" + "-" + "abcdefghijklmnopqrstuvwx";
    private static final String FAKE_KEY_2 = "sk" + "-" + "zyxwvutsrqponmlkjihg";

    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        Tracing.use(provider.get(Tracing.SCOPE), List.of(SECRET));
    }

    @AfterEach
    void tearDown() {
        Tracing.reset();
        provider.close();
    }

    /** A model that returns a fixed reply, or throws. */
    private static final class FixedModel implements LLMClient {
        private final String reply;
        private final LlmException failure;

        FixedModel(String reply, LlmException failure) {
            this.reply = reply;
            this.failure = failure;
        }

        @Override
        public String providerName() {
            return "Ollama";
        }

        @Override
        public String modelName() {
            return "llama3";
        }

        @Override
        public LlmResponse complete(LlmRequest request) {
            if (failure != null) {
                throw failure;
            }
            return new LlmResponse(reply, new TokenUsage(12, 5), "llama3:latest");
        }
    }

    private static String attr(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    private SpanData only() {
        List<SpanData> spans = exporter.getFinishedSpanItems();
        assertEquals(1, spans.size(), spans.toString());
        return spans.get(0);
    }

    @Test
    void modelCallIsOneChatSpanWithTheGenAiAttributesAndMessages() throws Exception {
        LlmRequest request = LlmRequest.of(List.of(ChatMessage.system("You plan meals."),
                ChatMessage.user("What can I cook?"))).withJsonMode(true).withMaxTokens(200);

        LlmResponse response = new TracingLlmClient(new FixedModel("{\"answer\":\"soup\"}", null)).complete(request);

        assertEquals("{\"answer\":\"soup\"}", response.content());
        SpanData span = only();
        assertEquals("chat llama3", span.getName());
        assertEquals("chat", attr(span, "gen_ai.operation.name"));
        assertEquals("ollama", attr(span, "gen_ai.provider.name"));
        assertEquals("llama3", attr(span, "gen_ai.request.model"));
        assertEquals("llama3:latest", attr(span, "gen_ai.response.model"));
        assertEquals(12L, span.getAttributes().get(AttributeKey.longKey("gen_ai.usage.input_tokens")));
        assertEquals(5L, span.getAttributes().get(AttributeKey.longKey("gen_ai.usage.output_tokens")));
        assertEquals(8, span.getAttributes().size(), "only attributes KUMA keeps: " + span.getAttributes());
        JsonNode input = JSON.readTree(attr(span, "gen_ai.input.messages"));
        assertEquals(2, input.size());
        assertEquals("system", input.get(0).get("role").asText());
        assertEquals("What can I cook?", input.get(1).get("content").asText());
        JsonNode output = JSON.readTree(attr(span, "gen_ai.output.messages"));
        assertEquals("assistant", output.get(0).get("role").asText());
        assertEquals("{\"answer\":\"soup\"}", output.get(0).get("content").asText());
        assertEquals(StatusCode.OK, span.getStatus().getStatusCode());
    }

    @Test
    void recordedMessagesAreRedacted() throws Exception {
        LlmRequest request = LlmRequest.of(List.of(ChatMessage.user(
                "My key is " + FAKE_KEY_1 + ", header Bearer abc.DEF-123 and token " + SECRET)));

        new TracingLlmClient(new FixedModel("Use " + FAKE_KEY_2 + " please", null)).complete(request);

        SpanData span = only();
        String recorded = span.getAttributes().toString();
        assertFalse(recorded.contains(FAKE_KEY_1), recorded);
        assertFalse(recorded.contains("abc.DEF-123"), recorded);
        assertFalse(recorded.contains(SECRET), recorded);
        assertFalse(recorded.contains(FAKE_KEY_2), recorded);
        assertTrue(attr(span, "gen_ai.input.messages").contains("<redacted>"));
    }

    @Test
    void longTextIsCutWithAVisibleMarker() throws Exception {
        String longText = "a".repeat(Tracing.MAX_CHARS + 500);

        new TracingLlmClient(new FixedModel(longText, null)).complete(LlmRequest.of(List.of(ChatMessage.user("hi"))));

        String content = JSON.readTree(attr(only(), "gen_ai.output.messages")).get(0).get("content").asText();
        assertTrue(content.startsWith("a".repeat(Tracing.MAX_CHARS)));
        assertTrue(content.endsWith("…[truncated, 500 more characters]"), content.substring(Tracing.MAX_CHARS));
        assertEquals("short", Tracing.record("short"));
    }

    @Test
    void longConversationsKeepTheFirstAndTheLatestMessages() throws Exception {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system("system prompt"));
        for (int i = 1; i <= 30; i++) {
            messages.add(ChatMessage.user("message " + i));
        }

        JsonNode recorded = JSON.readTree(TracingLlmClient.inputMessages(messages));

        assertEquals(TracingLlmClient.MAX_MESSAGES, recorded.size());
        assertEquals("system prompt", recorded.get(0).get("content").asText());
        assertEquals("message 30", recorded.get(recorded.size() - 1).get("content").asText());
    }

    @Test
    void aFailedModelCallIsAnErrorSpanAndTheExceptionIsUnchanged() {
        LlmException timeout = new LlmException(LlmErrorKind.TIMEOUT, "too slow", null);
        TracingLlmClient client = new TracingLlmClient(new FixedModel(null, timeout));

        LlmException thrown = assertThrows(LlmException.class,
                () -> client.complete(LlmRequest.of(List.of(ChatMessage.user("hi")))));

        assertSame(timeout, thrown);
        SpanData span = only();
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("TIMEOUT", attr(span, "error.type"));
        assertTrue(attr(span, "gen_ai.input.messages").contains("hi"));
    }

    @Test
    void toolCallIsAnExecuteToolSpanWithArgumentsAndResult() {
        Integer value = ToolSpans.record("multiply", "{\"left\":6,\"right\":7}", () -> 42,
                result -> new ToolSpans.Outcome(true, "{\"product\":" + result + "}"));

        assertEquals(42, value);
        SpanData span = only();
        assertEquals("execute_tool multiply", span.getName());
        assertEquals("execute_tool", attr(span, "gen_ai.operation.name"));
        assertEquals("multiply", attr(span, "gen_ai.tool.name"));
        assertEquals("{\"left\":6,\"right\":7}", attr(span, "gen_ai.tool.call.arguments"));
        assertEquals("{\"product\":42}", attr(span, "gen_ai.tool.call.result"));
        assertEquals(StatusCode.OK, span.getStatus().getStatusCode());
    }

    @Test
    void toolManagerCallsAreRecordedAndAFailedToolIsAnErrorSpan() {
        ToolResult result = new ToolManager().execute(new ToolCall("no_such_tool", null));

        assertFalse(result.ok());
        SpanData span = only();
        assertEquals("execute_tool no_such_tool", span.getName());
        assertEquals("{}", attr(span, "gen_ai.tool.call.arguments"));
        assertTrue(attr(span, "gen_ai.tool.call.result").startsWith("{\"error\":\"Unknown tool"));
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
    }

    @Test
    void toolArgumentsAndResultsAreRedacted() {
        ToolSpans.record("echo", "{\"text\":\"" + SECRET + "\"}", () -> "Bearer abcdef123",
                result -> new ToolSpans.Outcome(true, result));

        String recorded = only().getAttributes().toString();
        assertFalse(recorded.contains(SECRET), recorded);
        assertFalse(recorded.contains("abcdef123"), recorded);
    }

    @Test
    void aToolThatThrowsStillEndsItsSpanWithAResult() {
        assertThrows(IllegalStateException.class, () -> ToolSpans.record("broken", "{}",
                () -> { throw new IllegalStateException("boom"); }, result -> new ToolSpans.Outcome(true, "")));

        SpanData span = only();
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("{\"error\":\"IllegalStateException\"}", attr(span, "gen_ai.tool.call.result"));
    }

    @Test
    void outsideTheEvaluationNothingIsRecorded() throws Exception {
        Tracing.reset();

        String value = ToolSpans.record("noop", "{}", () -> "done", result -> new ToolSpans.Outcome(true, result));
        new TracingLlmClient(new FixedModel("ok", null)).complete(LlmRequest.of(List.of(ChatMessage.user("hi"))));
        Span span = Tracing.tracer().spanBuilder("x").startSpan();

        assertEquals("done", value);
        assertFalse(span.isRecording());
        assertTrue(exporter.getFinishedSpanItems().isEmpty());
    }
}
