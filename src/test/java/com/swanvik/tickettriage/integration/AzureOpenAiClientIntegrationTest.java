package com.swanvik.tickettriage.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.swanvik.tickettriage.model.ModelResult;
import com.swanvik.tickettriage.model.TriageModelClient;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Checks the request the Azure OpenAI settings produce, against a local stub instead of a live model.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class AzureOpenAiClientIntegrationTest {

    private record CapturedRequest(String path, String query, String apiKey, String body) {}

    private static final AtomicReference<CapturedRequest> CAPTURED = new AtomicReference<>();
    private static final HttpServer STUB = startStub();

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16.6-alpine");

    @Autowired
    private TriageModelClient modelClient;

    @Autowired
    private ObjectMapper objectMapper;

    @DynamicPropertySource
    static void azureSettings(DynamicPropertyRegistry registry) {
        registry.add("TRIAGE_LLM_PROVIDER", () -> "azure-openai");
        registry.add("SPRING_AI_CHAT_MODEL", () -> "openai");
        registry.add(
                "AZURE_OPENAI_ENDPOINT",
                () -> "http://localhost:" + STUB.getAddress().getPort() + "/");
        registry.add("AZURE_OPENAI_API_KEY", () -> "stub-azure-key");
        registry.add("AZURE_OPENAI_DEPLOYMENT", () -> "triage-deployment");
        registry.add("INTAKE_API_KEY", () -> "test-intake-key");
        registry.add("AGENT_API_KEY", () -> "test-agent-key");
    }

    @AfterAll
    static void stopStub() {
        STUB.stop(0);
    }

    @Test
    void sendsDeploymentKeyAndTokenLimitAndReadsUsage() {
        ModelResult result = modelClient.classify("system prompt", "user message");

        assertThat(result.rawJson()).isEqualTo("{\"category\":\"OUTAGE\"}");
        assertThat(result.modelName()).isEqualTo("stub-model");
        assertThat(result.promptTokens()).isEqualTo(11);
        assertThat(result.completionTokens()).isEqualTo(7);

        CapturedRequest request = CAPTURED.get();
        assertThat(request.path()).isEqualTo("/openai/deployments/triage-deployment/chat/completions");
        assertThat(request.query()).startsWith("api-version=");
        assertThat(request.apiKey()).isEqualTo("stub-azure-key");

        JsonNode body = objectMapper.readTree(request.body());
        assertThat(body.get("max_completion_tokens").asInt()).isEqualTo(512);
        assertThat(body.has("max_tokens")).isFalse();
        assertThat(body.get("temperature").asDouble()).isEqualTo(1.0);
        assertThat(body.get("messages").size()).isEqualTo(2);
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                CAPTURED.set(new CapturedRequest(
                        exchange.getRequestURI().getPath(),
                        exchange.getRequestURI().getQuery(),
                        exchange.getRequestHeaders().getFirst("api-key"),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                byte[] response = """
                        {"id":"stub-1","object":"chat.completion","created":1,"model":"stub-model",
                         "choices":[{"index":0,"finish_reason":"stop",
                           "message":{"role":"assistant","content":"{\\"category\\":\\"OUTAGE\\"}"}}],
                         "usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException("Could not start the model stub", ex);
        }
    }
}
