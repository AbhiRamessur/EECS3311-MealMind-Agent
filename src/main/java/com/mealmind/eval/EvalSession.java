package com.mealmind.eval;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mealmind.app.ApplicationContext;
import com.mealmind.app.Startup;
import com.mealmind.config.AppConfig;
import com.mealmind.llm.LlmClientFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * The {@code --eval-session} mode: the protocol between the KUMA course runner and MealMind.
 *
 * <p>The runner starts one process per Case and sends one UTF-8 JSON object per line on standard input,
 * {@code {"id": "1", "input": "<request>", "otlp": {...}}}. Each request is answered with exactly one JSON line on
 * standard output, {@code {"id": "1", "output": "<answer>", "telemetry_export_ok": false}}, flushed at once.
 * Standard output carries nothing else: while the session runs, {@link System#out} is redirected to standard
 * error, and all diagnostics go there. The {@code otlp} object is accepted and ignored (it is never logged).
 *
 * <p>One process is one session: one {@link ApplicationContext} for all requests, so state is kept from one
 * request to the next. It starts from the {@link StartingState} in a fresh temporary directory under
 * {@code java.io.tmpdir} (never under the working directory), which is deleted at the end. The AI settings come
 * from the environment as usual; with AI disabled everything here still works, because the {@link EvalRouter}
 * uses rules only.
 *
 * <p>Each request runs under a {@value #DEADLINE_SECONDS}-second deadline (the runner allows 120 s). A request that
 * fails or times out gets a short, safe answer and the session continues; details go to standard error only.
 * Invalid JSON, a missing string {@code id} or {@code input}, or a closed output pipe is a protocol failure: a
 * message on standard error and exit status {@link #PROTOCOL_FAILURE}. End of input exits with 0.
 */
public final class EvalSession {

    /** Exit status for a protocol or I/O failure. */
    public static final int PROTOCOL_FAILURE = 5;
    /** The deadline for one request, in seconds. */
    public static final int DEADLINE_SECONDS = 90;
    /** Answers longer than this many UTF-8 bytes are cut, with a note. */
    public static final int MAX_OUTPUT_BYTES = 900 * 1024;

    /** The variable with the timeout of one model call. */
    static final String TIMEOUT_VARIABLE = "LLM_TIMEOUT_SECONDS";
    /** The model-call timeout used in evaluation unless the environment sets one. */
    static final int EVAL_TIMEOUT_SECONDS = 25;

    static final String TRUNCATED_NOTE = "\n[Answer truncated: it was longer than 900 KB.]";
    static final String FAILED_ANSWER = "Sorry, something went wrong while handling that request. Please try again"
            + " or ask for something else.";
    static final String TIMEOUT_ANSWER = "Sorry, that request took too long and was stopped. Please try again or ask"
            + " for something else.";

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(JsonGenerator.Feature.ESCAPE_NON_ASCII, true);

    private final InputStream in;
    private final PrintStream out;
    private final PrintStream err;
    private final Map<String, String> env;
    private final Path envFile;
    private final Clock clock;
    private final Path tempBase;
    private final Duration deadline;

    EvalSession(InputStream in, PrintStream out, PrintStream err, Map<String, String> env, Path envFile, Clock clock,
                Path tempBase, Duration deadline) {
        this.in = Objects.requireNonNull(in, "in");
        this.out = Objects.requireNonNull(out, "out");
        this.err = Objects.requireNonNull(err, "err");
        this.env = Map.copyOf(Objects.requireNonNull(env, "env"));
        this.envFile = Objects.requireNonNull(envFile, "envFile");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.tempBase = Objects.requireNonNull(tempBase, "tempBase");
        this.deadline = Objects.requireNonNull(deadline, "deadline");
    }

    /**
     * Runs one evaluation session until end of input, with the temporary directory under {@code java.io.tmpdir}.
     *
     * @param in      the requests
     * @param out     where the JSON answers go (nothing else is written here)
     * @param err     where diagnostics go
     * @param env     environment variables (the AI settings)
     * @param envFile the {@code .env} file with AI settings (it may not exist)
     * @param clock   the clock for "today" (expiry dates of the starting state)
     * @return 0 at end of input, or {@link #PROTOCOL_FAILURE}
     */
    public static int run(InputStream in, PrintStream out, PrintStream err, Map<String, String> env, Path envFile,
                          Clock clock) {
        return new EvalSession(in, out, err, env, envFile, clock, Path.of(System.getProperty("java.io.tmpdir")),
                Duration.ofSeconds(DEADLINE_SECONDS)).run();
    }

    /**
     * Runs the session.
     *
     * @return 0 at end of input, or {@link #PROTOCOL_FAILURE}
     */
    int run() {
        PrintStream previousOut = System.out;
        System.setOut(err);
        Path dataDir = null;
        ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "eval-request");
            thread.setDaemon(true);
            return thread;
        });
        try {
            dataDir = Files.createTempDirectory(tempBase, "mealmind-eval-");
            err.println("eval-session: data directory " + dataDir);
            ApplicationContext ctx = ApplicationContext.create(dataDir, clock, err::println);
            StartingState.load().applyTo(ctx);
            Map<String, String> aiEnv = evalEnvironment(env);
            Optional<String> aiProblem = Startup.configureAi(ctx, aiEnv, envFile);
            aiProblem.ifPresent(problem -> err.println("eval-session: " + problem));
            EvalLlmBudget budget = null;
            if (aiProblem.isEmpty()) {
                // The same client as the normal application, wrapped so each Input's model calls stay in budget.
                budget = new EvalLlmBudget(LlmClientFactory.create(AppConfig.load(envFile, aiEnv)));
                ctx.llm().useClient(budget);
                err.println("eval-session: AI provider " + budget.providerName() + ", model " + budget.modelName()
                        + ", " + aiEnv.get(TIMEOUT_VARIABLE) + " s per model call, at most "
                        + EvalLlmBudget.DEFAULT_MAX_CALLS + " calls and " + EvalLlmBudget.DEFAULT_BUDGET.toSeconds()
                        + " s of model time per request");
            }
            EvalRouter router = new EvalRouter(ctx, budget);
            return serve(router, worker);
        } catch (IOException | RuntimeException e) {
            err.println("eval-session: could not start the session: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()));
            return PROTOCOL_FAILURE;
        } finally {
            worker.shutdownNow();
            System.setOut(previousOut);
            deleteQuietly(dataDir);
        }
    }

    /**
     * The environment for the AI settings of an evaluation session: as given, with {@value #TIMEOUT_VARIABLE} set
     * to {@value #EVAL_TIMEOUT_SECONDS} seconds unless the environment sets it.
     */
    static Map<String, String> evalEnvironment(Map<String, String> env) {
        Map<String, String> copy = new HashMap<>(env);
        copy.putIfAbsent(TIMEOUT_VARIABLE, String.valueOf(EVAL_TIMEOUT_SECONDS));
        return Map.copyOf(copy);
    }

    private int serve(EvalRouter router, ExecutorService worker) {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        int lineNumber = 0;
        while (true) {
            String line;
            try {
                line = reader.readLine();
            } catch (IOException e) {
                err.println("eval-session: could not read standard input: " + e.getMessage());
                return PROTOCOL_FAILURE;
            }
            if (line == null) {
                err.println("eval-session: end of input after " + lineNumber + " request(s)");
                return 0;
            }
            lineNumber++;
            if (lineNumber == 1 && line.startsWith("﻿")) {
                // Windows PowerShell 5.1 puts a UTF-8 byte order mark in front of piped input.
                line = line.substring(1);
            }
            if (line.isBlank()) {
                continue;
            }
            Optional<Request> request = parse(line, lineNumber);
            if (request.isEmpty()) {
                return PROTOCOL_FAILURE;
            }
            String input = request.get().input();
            String answer = answerWithinDeadline(worker, request.get().id(), () -> router.answer(input));
            if (!write(request.get().id(), answer)) {
                err.println("eval-session: standard output is closed; stopping");
                return PROTOCOL_FAILURE;
            }
        }
    }

    private record Request(String id, String input) {
    }

    /** Parses one request line; reports a protocol problem on standard error (never the line's otlp part). */
    private Optional<Request> parse(String line, int lineNumber) {
        JsonNode node;
        try {
            node = JSON.readTree(line);
        } catch (JsonProcessingException e) {
            err.println("eval-session: protocol error on line " + lineNumber + ": not valid JSON");
            return Optional.empty();
        }
        if (node == null || !node.isObject()) {
            err.println("eval-session: protocol error on line " + lineNumber + ": expected a JSON object");
            return Optional.empty();
        }
        JsonNode id = node.get("id");
        JsonNode input = node.get("input");
        if (id == null || !id.isTextual()) {
            err.println("eval-session: protocol error on line " + lineNumber + ": \"id\" must be a string");
            return Optional.empty();
        }
        if (input == null || !input.isTextual()) {
            err.println("eval-session: protocol error on line " + lineNumber + ": \"input\" must be a string");
            return Optional.empty();
        }
        return Optional.of(new Request(id.asText(), input.asText()));
    }

    /** Runs one request's work under the deadline; a timeout or any failure becomes a short safe answer. */
    String answerWithinDeadline(ExecutorService worker, String id, Callable<String> work) {
        Future<String> future = worker.submit(work);
        try {
            return future.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            err.println("eval-session: request " + id + " exceeded " + deadline.toMillis() + " ms");
            return TIMEOUT_ANSWER;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            err.println("eval-session: request " + id + " failed: " + cause.getClass().getSimpleName()
                    + (cause.getMessage() == null ? "" : ": " + cause.getMessage()));
            return FAILED_ANSWER;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return FAILED_ANSWER;
        }
    }

    /** Writes one answer line; returns false if standard output is closed. */
    private boolean write(String id, String answer) {
        ObjectNode response = JSON.createObjectNode();
        response.put("id", id);
        response.put("output", truncate(answer));
        response.put("telemetry_export_ok", false);
        try {
            byte[] bytes = (JSON.writeValueAsString(response) + "\n").getBytes(StandardCharsets.UTF_8);
            out.write(bytes);
            out.flush();
        } catch (IOException e) {
            return false;
        }
        return !out.checkError();
    }

    /** Cuts an answer longer than {@link #MAX_OUTPUT_BYTES} UTF-8 bytes and appends a note. */
    static String truncate(String answer) {
        byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_OUTPUT_BYTES) {
            return answer;
        }
        int keep = MAX_OUTPUT_BYTES - TRUNCATED_NOTE.length();
        // Back up to the start of a UTF-8 character so the cut text stays valid.
        while (keep > 0 && (bytes[keep] & 0xC0) == 0x80) {
            keep--;
        }
        return new String(bytes, 0, keep, StandardCharsets.UTF_8) + TRUNCATED_NOTE;
    }

    private void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    err.println("eval-session: could not delete " + path + ": " + e.getMessage());
                }
            });
        } catch (IOException e) {
            err.println("eval-session: could not delete " + dir + ": " + e.getMessage());
        }
    }
}
