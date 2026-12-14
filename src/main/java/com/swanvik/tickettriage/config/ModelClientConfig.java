package com.swanvik.tickettriage.config;

import com.swanvik.tickettriage.model.FakeTriageClient;
import com.swanvik.tickettriage.model.SpringAiTriageClient;
import com.swanvik.tickettriage.model.TriageModelClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ModelClientConfig {

    @Bean
    public TriageModelClient triageModelClient(
            TriageProperties properties,
            ObjectProvider<ChatModel> chatModelProvider
    ) {
        if ("fake".equalsIgnoreCase(properties.llmProvider())) {
            return new FakeTriageClient();
        }
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            throw new IllegalStateException(
                    "TRIAGE_LLM_PROVIDER is set to '" + properties.llmProvider()
                            + "' but no Spring AI ChatModel bean is active. "
                            + "Set SPRING_AI_CHAT_MODEL=azure-openai or ollama, or use TRIAGE_LLM_PROVIDER=fake."
            );
        }
        return new SpringAiTriageClient(chatModel, properties.llmProvider(), properties.modelTimeoutMs());
    }
}
