package com.mealmind.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mealmind.llm.ChatMessage;
import com.mealmind.llm.LLMClient;
import com.mealmind.llm.LlmRequest;
import com.mealmind.llm.LlmResponse;
import com.mealmind.llm.TokenUsage;
import com.mealmind.telemetry.Tracing;
import com.mealmind.telemetry.TracingLlmClient;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Per-Input traces of the evaluation session: settings, delivery check, span tree and secrets (no network). */
class EvalTelemetryTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOKEN = "kuma-otlp-token-ABC123xyz789";

    @TempDir
    Path dir;

    @AfterEach
    void tearDown() {
        Tracing.reset();
    }

    private record Result(int status, String out, String err) {
        List<JsonNode> answers() throws Exception {
            List<JsonNode> nodes = new ArrayList<>();
            for (String line : out.split("\n")) {
                if (!line.isBlank()) {
                    nodes.add(JSON.readTree(line));
                }
            }
            return nodes;
        }
    }

    private static Map<String, Object> runnerSettings() {
        return runnerSettings(TOKEN);
    }

    private static Map<String, Object> runnerSettings(String token) {
        Map<String, Object> otlp = new LinkedHashMap<>();
        otlp.put(EvalTrace.ENDPOINT, "http://127.0.0.1:4318/v1/traces");
        otlp.put(EvalTrace.PROTOCOL, "http/protobuf");
        otlp.put(EvalTrace.HEADERS, "Authorization=Bearer " + token);
        return otlp;
    }

    private static String line(String id, String input, Object otlp) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("id", id);
        request.put("input", input);
        if (otlp != null) {
            request.put("otlp", otlp);
        }
        return JSON.writeValueAsString(request) + "\n";
    }

    /** Runs a session with AI off and the given exporter factory (never the real OTLP exporter). */
    private Result run(String stdin, Function<EvalTrace.Settings, SpanExporter> exporters) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = new EvalSession(new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                Map.of(), dir.resolve("no-such.env"), Clock.systemUTC(), dir, Duration.ofSeconds(30), exporters).run();
        return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    /** One in-memory exporter for every Input of a session: each Input's trace closes it, so shutdown is ignored. */
    private static Function<EvalTrace.Settings, SpanExporter> shared(InMemorySpanExporter memory) {
        SpanExporter keepOpen = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                return memory.export(spans);
            }

            @Override
            public CompletableResultCode flush() {
                return memory.flush();
            }

            @Override
            public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
            }
        };
        return settings -> keepOpen;
    }

    private static String attr(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    private static SpanData named(List<SpanData> spans, String name) {
        return spans.stream().filter(s -> s.getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no span " + name + " in " + spans));
    }

    @Test
    void theRunnersSettingsAreAcceptedAndTheTokenIsNeverShown() {
        Optional<EvalTrace.Settings> settings = EvalTrace.settings(JSON.valueToTree(runnerSettings()));

        assertTrue(settings.isPresent());
        assertEquals("http://127.0.0.1:4318/v1/traces", settings.get().endpoint());
        assertEquals(TOKEN, settings.get().token());
        assertFalse(settings.get().toString().contains(TOKEN));
    }

    @Test
    void missingOrMalformedSettingsAreRejectedWithoutThrowing() throws Exception {
        List<JsonNode> bad = new ArrayList<>();
        bad.add(null);
        bad.add(JSON.readTree("\"text\""));
        bad.add(JSON.readTree("[]"));
        bad.add(JSON.readTree("{}"));
        for (String key : List.of(EvalTrace.ENDPOINT, EvalTrace.PROTOCOL, EvalTrace.HEADERS)) {
            Map<String, Object> missing = runnerSettings();
            missing.remove(key);
            bad.add(JSON.valueToTree(missing));
            Map<String, Object> notText = runnerSettings();
            notText.put(key, 42);
            bad.add(JSON.valueToTree(notText));
        }
        Map<String, Object> grpc = runnerSettings();
        grpc.put(EvalTrace.PROTOCOL, "grpc");
        bad.add(JSON.valueToTree(grpc));
        Map<String, Object> noBearer = runnerSettings();
        noBearer.put(EvalTrace.HEADERS, "Authorization=Basic abc");
        bad.add(JSON.valueToTree(noBearer));
        Map<String, Object> blankToken = runnerSettings();
        blankToken.put(EvalTrace.HEADERS, "Authorization=Bearer   ");
        bad.add(JSON.valueToTree(blankToken));

        for (JsonNode otlp : bad) {
            assertTrue(EvalTrace.settings(otlp).isEmpty(), String.valueOf(otlp));
        }
    }

    @Test
    void eachInputIsOneDeliveredTraceWithAnAgentSpanAndToolSpans() throws Exception {
        InMemorySpanExporter exporter = InMemorySpanExporter.create();

        Result result = run(line("1", "What's in my pantry?", runnerSettings())
                + line("2", "add oat milk 2 l", runnerSettings()), shared(exporter));

        assertEquals(0, result.status(), result.err());
        List<JsonNode> answers = result.answers();
        assertEquals(2, answers.size());
        assertTrue(answers.get(0).get("telemetry_export_ok").asBoolean(), result.err());
        assertTrue(answers.get(1).get("telemetry_export_ok").asBoolean(), result.err());
        assertTrue(answers.get(1).get("output").asText().contains("Added Oat milk"));

        List<SpanData> spans = exporter.getFinishedSpanItems();
        List<SpanData> agents = spans.stream().filter(s -> s.getName().equals("invoke_agent mealmind")).toList();
        assertEquals(2, agents.size());
        assertNotEquals(agents.get(0).getTraceId(), agents.get(1).getTraceId(), "one trace per Input");
        assertEquals("invoke_agent", attr(agents.get(0), "gen_ai.operation.name"));

        SpanData show = named(spans, "execute_tool mealmind_pantry_list");
        assertEquals(agents.get(0).getTraceId(), show.getTraceId());
        assertEquals(agents.get(0).getSpanId(), show.getParentSpanId(), "the tool span is a child of the agent span");
        assertEquals("{\"command\":[\"pantry\",\"list\"]}", attr(show, "gen_ai.tool.call.arguments"));
        assertTrue(attr(show, "gen_ai.tool.call.result").contains("Basmati rice"));

        SpanData add = named(spans, "execute_tool mealmind_pantry_add");
        assertEquals(agents.get(1).getSpanId(), add.getParentSpanId());
        assertEquals("mealmind_pantry_add", attr(add, "gen_ai.tool.name"));
        assertTrue(attr(add, "gen_ai.tool.call.arguments").contains("Oat milk"));
    }

    @Test
    void exportIsReportedOnlyWhenItWasConfirmed() throws Exception {
        SpanExporter failing = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                return CompletableResultCode.ofFailure();
            }

            @Override
            public CompletableResultCode flush() {
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
            }
        };

        Result result = run(line("1", "What's in my pantry?", runnerSettings()), settings -> failing);

        JsonNode answer = result.answers().get(0);
        assertFalse(answer.get("telemetry_export_ok").asBoolean());
        assertTrue(answer.get("output").asText().contains("Basmati rice"), "the actual answer is still returned");
        assertTrue(result.err().contains("trace export for request 1 was not confirmed"));
    }

    @Test
    void anExporterThatCannotBeCreatedDoesNotBreakTheAnswer() throws Exception {
        Result result = run(line("1", "What's in my pantry?", runnerSettings()), settings -> {
            throw new IllegalArgumentException("bad endpoint " + settings.endpoint());
        });

        assertEquals(0, result.status());
        assertFalse(result.answers().get(0).get("telemetry_export_ok").asBoolean());
        assertTrue(result.answers().get(0).get("output").asText().contains("Basmati rice"));
    }

    @Test
    void missingOrMalformedOtlpNeverCrashesAnInput() throws Exception {
        InMemorySpanExporter exporter = InMemorySpanExporter.create();

        Result result = run(line("1", "What's in my pantry?", null) + line("2", "show my profile", "not an object")
                + line("3", "undo", Map.of(EvalTrace.ENDPOINT, "x")), shared(exporter));

        assertEquals(0, result.status(), result.err());
        List<JsonNode> answers = result.answers();
        assertEquals(3, answers.size());
        for (JsonNode answer : answers) {
            assertFalse(answer.get("telemetry_export_ok").asBoolean());
            assertFalse(answer.get("output").asText().isBlank());
        }
        assertTrue(exporter.getFinishedSpanItems().isEmpty());
        assertEquals(1, result.err().split("no usable OTLP settings", -1).length - 1, "reported once");
    }

    @Test
    void theRunnersHeaderAndTokenNeverAppearInStdoutStderrOrAnySpan() throws Exception {
        InMemorySpanExporter exporter = InMemorySpanExporter.create();

        Result result = run(line("1", "What's in my pantry?", runnerSettings())
                + line("2", "add milk 2 l", runnerSettings()) + line("3", "undo", runnerSettings()), shared(exporter));

        assertEquals(0, result.status(), result.err());
        for (String text : List.of(result.out(), result.err())) {
            assertFalse(text.contains(TOKEN), text);
            assertFalse(text.contains("Authorization"), text);
            assertFalse(text.contains("Bearer"), text);
        }
        List<SpanData> spans = exporter.getFinishedSpanItems();
        assertTrue(spans.size() >= 6, spans.toString());
        for (SpanData span : spans) {
            assertFalse(span.toString().contains(TOKEN), span.toString());
            assertFalse(span.toString().contains("Authorization"), span.toString());
        }
    }

    @Test
    void aTokenTypedIntoAnInputIsRedactedInTheSpans() throws Exception {
        InMemorySpanExporter exporter = InMemorySpanExporter.create();

        // A token made of letters, so the router accepts it as an ordinary value and records it in a span.
        String token = "zqxwvutsrqponmlk";
        Result result = run(line("1", "add " + token + " 2 l", runnerSettings(token))
                + line("2", "add Bearer abcdef 3 l", runnerSettings(token)), shared(exporter));

        assertEquals(0, result.status(), result.err());
        assertFalse(result.err().contains(token), result.err());
        List<SpanData> spans = exporter.getFinishedSpanItems();
        for (SpanData span : spans) {
            assertFalse(span.toString().toLowerCase(java.util.Locale.ROOT).contains(token), span.toString());
            assertFalse(span.toString().contains("Bearer abcdef"), span.toString());
        }
        List<SpanData> added = spans.stream()
                .filter(s -> s.getName().equals("execute_tool mealmind_pantry_add")).toList();
        assertEquals(2, added.size(), spans.toString());
        for (SpanData span : added) {
            assertTrue(attr(span, "gen_ai.tool.call.arguments").contains("<redacted>"));
        }
    }

    @Test
    void theModelSpanKeepsTheRequestContextAcrossTheBudgetThread() throws Exception {
        InMemorySpanExporter exporter = InMemorySpanExporter.create();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        Tracing.use(provider.get(Tracing.SCOPE), List.of());
        AtomicReference<SpanContext> seenByModel = new AtomicReference<>();
        LLMClient model = new LLMClient() {
            @Override
            public String providerName() {
                return "Scripted";
            }

            @Override
            public String modelName() {
                return "m";
            }

            @Override
            public LlmResponse complete(LlmRequest request) {
                seenByModel.set(Span.current().getSpanContext());
                return new LlmResponse("ok", TokenUsage.ZERO, "m");
            }
        };
        TracingLlmClient traced = new TracingLlmClient(new EvalLlmBudget(model));
        Span agent = Tracing.tracer().spanBuilder("invoke_agent mealmind").startSpan();

        try (var ignored = agent.makeCurrent()) {
            traced.complete(LlmRequest.of(List.of(ChatMessage.user("hi"))));
        } finally {
            agent.end();
        }
        List<SpanData> spans = exporter.getFinishedSpanItems();
        provider.close();

        SpanData chat = named(spans, "chat m");
        assertEquals(agent.getSpanContext().getSpanId(), chat.getParentSpanId());
        assertEquals(chat.getSpanId(), seenByModel.get().getSpanId(), "the budget's pool thread keeps the context");
    }
}
