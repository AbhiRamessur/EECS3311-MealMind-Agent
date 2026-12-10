package com.mealmind.eval;

import com.mealmind.llm.ChatMessage;
import com.mealmind.llm.LLMClient;
import com.mealmind.llm.LlmErrorKind;
import com.mealmind.llm.LlmException;
import com.mealmind.llm.LlmRequest;
import com.mealmind.llm.LlmResponse;
import com.mealmind.llm.TokenUsage;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * A scripted model for the eval tests, like the scripted clients of the agent and CLI tests (which are private to
 * their packages): it returns the queued replies in order, records every request and never uses the network.
 * With a delay it sleeps first, to test the time budget.
 */
final class ScriptedModel implements LLMClient {

    final List<LlmRequest> requests = new CopyOnWriteArrayList<>();
    private final ArrayDeque<String> replies = new ArrayDeque<>();
    private Duration delay = Duration.ZERO;

    ScriptedModel reply(String... contents) {
        replies.addAll(List.of(contents));
        return this;
    }

    ScriptedModel delay(Duration value) {
        delay = value;
        return this;
    }

    /** All the text sent to the model in one request, for checks on what it was told. */
    static String text(LlmRequest request) {
        return request.messages().stream().map(ChatMessage::content).collect(Collectors.joining("\n"));
    }

    @Override
    public String providerName() {
        return "ScriptedAI";
    }

    @Override
    public String modelName() {
        return "scripted-model";
    }

    @Override
    public LlmResponse complete(LlmRequest request) {
        requests.add(request);
        if (!delay.isZero()) {
            try {
                Thread.sleep(delay.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LlmException(LlmErrorKind.INTERRUPTED, "interrupted", e);
            }
        }
        if (replies.isEmpty()) {
            throw new LlmException(LlmErrorKind.BAD_RESPONSE, "No scripted reply left", null);
        }
        return new LlmResponse(replies.remove(), new TokenUsage(300, 120), "scripted-model");
    }
}
