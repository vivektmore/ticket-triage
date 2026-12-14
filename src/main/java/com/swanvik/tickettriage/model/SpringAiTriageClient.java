package com.swanvik.tickettriage.model;

import com.swanvik.tickettriage.domain.TriageException.ModelUnavailableException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

public class SpringAiTriageClient implements TriageModelClient {

    // Virtual threads, so a call that hits the timeout can be interrupted and its thread released.
    private static final ExecutorService MODEL_CALLS = Executors.newVirtualThreadPerTaskExecutor();

    private final ChatModel chatModel;
    private final String providerLabel;
    private final long timeoutMs;

    public SpringAiTriageClient(ChatModel chatModel, String providerLabel, long timeoutMs) {
        this.chatModel = chatModel;
        this.providerLabel = providerLabel;
        this.timeoutMs = timeoutMs;
    }

    @Override
    public ModelResult classify(String systemPrompt, String userMessage) {
        long startNanos = System.nanoTime();
        Prompt prompt = new Prompt(List.of(new SystemMessage(systemPrompt), new UserMessage(userMessage)));

        Future<ChatResponse> call = MODEL_CALLS.submit(() -> chatModel.call(prompt));
        try {
            ChatResponse response = call.get(timeoutMs, TimeUnit.MILLISECONDS);

            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            String content =
                    response.getResult() != null && response.getResult().getOutput() != null
                            ? response.getResult().getOutput().getText()
                            : "";

            int promptTokens = 0;
            int completionTokens = 0;
            String modelName = providerLabel;
            if (response.getMetadata() != null) {
                if (response.getMetadata().getModel() != null
                        && !response.getMetadata().getModel().isBlank()) {
                    modelName = response.getMetadata().getModel();
                }
                Usage usage = response.getMetadata().getUsage();
                if (usage != null) {
                    promptTokens = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
                    completionTokens = usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;
                }
            }
            return new ModelResult(content, modelName, promptTokens, completionTokens, latencyMs);
        } catch (TimeoutException ex) {
            call.cancel(true);
            throw new ModelUnavailableException("Model call timed out after " + timeoutMs + "ms", ex);
        } catch (InterruptedException ex) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw new ModelUnavailableException("Model call interrupted", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
            throw new ModelUnavailableException("Model call failed: " + cause.getMessage(), cause);
        } catch (RuntimeException ex) {
            throw new ModelUnavailableException("Model response could not be read: " + ex.getMessage(), ex);
        }
    }
}
