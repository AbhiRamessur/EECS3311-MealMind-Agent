package com.mealmind.eval;

import com.mealmind.llm.LLMClient;
import com.mealmind.llm.LlmErrorKind;
import com.mealmind.llm.LlmException;
import com.mealmind.llm.LlmRequest;
import com.mealmind.llm.LlmResponse;
import io.opentelemetry.context.Context;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

/**
 * Wraps the session's model client (a Decorator) and limits the model calls of one evaluation Input: at most
 * {@code maxCalls} calls, and none after the Input's time budget is used up. Each call is also cut off when the
 * budget runs out, whatever the client's own timeout and retries would allow, so an Input always finishes well
 * inside the runner's 120-second limit. A call that is refused or cut off throws {@link LlmException} with
 * {@link LlmErrorKind#TIMEOUT}, which the AI features already handle as a failed model call.
 *
 * <p>{@link #startInput()} resets the budget; the router calls it at the start of every Input.
 */
public final class EvalLlmBudget implements LLMClient {

    /** The default time budget for the model calls of one Input. */
    public static final Duration DEFAULT_BUDGET = Duration.ofSeconds(75);
    /** The default number of model calls per Input: one classifier call and up to seven for the feature. */
    public static final int DEFAULT_MAX_CALLS = 8;
    /** A call is not started with less time than this left. */
    static final Duration MIN_TIME_FOR_A_CALL = Duration.ofSeconds(3);

    private final LLMClient delegate;
    private final Duration budget;
    private final int maxCalls;
    private final Duration minTimeForACall;
    private final LongSupplier nanoTime;
    private final ExecutorService caller = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "eval-model-call");
        thread.setDaemon(true);
        return thread;
    });
    private long deadline;
    private int callsLeft;

    /**
     * Creates a budget with the default limits.
     *
     * @param delegate the real client
     */
    public EvalLlmBudget(LLMClient delegate) {
        this(delegate, DEFAULT_BUDGET, DEFAULT_MAX_CALLS, System::nanoTime);
    }

    EvalLlmBudget(LLMClient delegate, Duration budget, int maxCalls, LongSupplier nanoTime) {
        this(delegate, budget, maxCalls, MIN_TIME_FOR_A_CALL, nanoTime);
    }

    EvalLlmBudget(LLMClient delegate, Duration budget, int maxCalls, Duration minTimeForACall, LongSupplier nanoTime) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.budget = Objects.requireNonNull(budget, "budget");
        this.maxCalls = maxCalls;
        this.minTimeForACall = Objects.requireNonNull(minTimeForACall, "minTimeForACall");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        startInput();
    }

    /** Starts the budget of a new Input. */
    public synchronized void startInput() {
        deadline = nanoTime.getAsLong() + budget.toNanos();
        callsLeft = maxCalls;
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
    public LlmResponse complete(LlmRequest request) {
        long remaining;
        synchronized (this) {
            remaining = deadline - nanoTime.getAsLong();
            if (callsLeft <= 0) {
                throw new LlmException(LlmErrorKind.TIMEOUT,
                        "The model-call budget for this request is used up (" + maxCalls + " calls)", null);
            }
            if (remaining < minTimeForACall.toNanos()) {
                throw new LlmException(LlmErrorKind.TIMEOUT, "The time budget for this request is used up", null);
            }
            callsLeft--;
        }
        // The call runs on a pool thread; it keeps the caller's trace context (the model span).
        Future<LlmResponse> call = caller.submit(Context.current().wrap(() -> delegate.complete(request)));
        try {
            return call.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            call.cancel(true);
            throw new LlmException(LlmErrorKind.TIMEOUT, "The model did not answer within this request's time budget",
                    null);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof LlmException llm) {
                throw llm;
            }
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new LlmException(LlmErrorKind.BAD_RESPONSE, "The model call failed", null);
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw new LlmException(LlmErrorKind.INTERRUPTED, "The model call was interrupted", null);
        }
    }
}
