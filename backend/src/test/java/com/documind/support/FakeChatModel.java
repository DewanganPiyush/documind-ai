package com.documind.support;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Deterministic, offline {@link ChatModel} for integration tests. Supports programmable responses and failure
 * injection without replacing the cached Spring application context.
 */
public class FakeChatModel implements ChatModel {

    public static final String DEFAULT_MODEL = "fake-chat-model";
    public static final String DEFAULT_RESPONSE = "Grounded test answer [1].";

    private final AtomicReference<Function<Prompt, String>> responder =
            new AtomicReference<>(prompt -> DEFAULT_RESPONSE);
    private final AtomicReference<RuntimeException> failure = new AtomicReference<>();
    private final List<Prompt> recordedPrompts = new CopyOnWriteArrayList<>();

    @Override
    public ChatResponse call(Prompt prompt) {
        recordedPrompts.add(prompt);
        RuntimeException toThrow = failure.get();
        if (toThrow != null) {
            throw toThrow;
        }
        String text = responder.get().apply(prompt);
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .model(DEFAULT_MODEL)
                .build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))), metadata);
    }

    public void willRespond(Function<Prompt, String> nextResponder) {
        failure.set(null);
        responder.set(nextResponder);
    }

    public void willThrow(RuntimeException exception) {
        failure.set(exception);
    }

    public List<Prompt> recordedPrompts() {
        return List.copyOf(recordedPrompts);
    }

    public void reset() {
        failure.set(null);
        responder.set(prompt -> DEFAULT_RESPONSE);
        recordedPrompts.clear();
    }
}
