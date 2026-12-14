package com.swanvik.tickettriage.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swanvik.tickettriage.config.TriageProperties;
import com.swanvik.tickettriage.domain.TicketPriority;
import com.swanvik.tickettriage.domain.TicketRules;
import com.swanvik.tickettriage.domain.TriageDecision;
import com.swanvik.tickettriage.domain.TriageException.InvalidTriageOutputException;
import com.swanvik.tickettriage.domain.TriageException.ModelUnavailableException;
import com.swanvik.tickettriage.domain.TriageOutputParser;
import com.swanvik.tickettriage.model.ModelResult;
import com.swanvik.tickettriage.model.TriageModelClient;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Live evaluation runner against Azure OpenAI or local Ollama.
 * Excluded from default CI; run manually with:
 *   mvn test -Plive-eval -DTRIAGE_LLM_PROVIDER=azure-openai -DSPRING_AI_CHAT_MODEL=azure-openai
 * Set TRIAGE_INPUT_COST_PER_1K_USD and TRIAGE_OUTPUT_COST_PER_1K_USD to the deployed model's prices first,
 * or the cost column is priced at the defaults.
 */
@Tag("live-eval")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(
        properties = {"triage.intake-api-key=live-eval-intake-key", "triage.agent-api-key=live-eval-agent-key"})
@Testcontainers
class LiveTriageEvalTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16.6-alpine");

    @Autowired
    private TriageModelClient modelClient;

    @Autowired
    private TriageProperties properties;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void runLiveEvaluationAndPrintMarkdownReport() throws Exception {
        System.out.println("\n### Live Eval Markdown Rows (" + LocalDate.now() + ", rates "
                + properties.inputCostPer1kUsd() + " / " + properties.outputCostPer1kUsd() + " USD per 1k tokens)");
        System.out.println(
                "| Set | Provider / Model | Category Accuracy | P1 Recall | Fallback Rate | p95 Latency | Avg Cost / Ticket |");
        System.out.println("|---|---|---|---|---|---|---|");

        double coreP1Recall = evaluate("evals/tickets-60.json");
        evaluate("evals/tickets-hard-20.json");

        // The core set is a regression gate; the hard set is reported only.
        assertThat(coreP1Recall).isEqualTo(100.0);
    }

    private double evaluate(String resource) throws Exception {
        List<EvalCase> cases;
        try (InputStream is = new ClassPathResource(resource).getInputStream()) {
            cases = objectMapper.readValue(is, new TypeReference<>() {});
        }
        String systemPrompt = new ClassPathResource("prompts/" + properties.promptVersion() + ".txt")
                .getContentAsString(StandardCharsets.UTF_8);

        int categoryCorrect = 0;
        int expectedP1 = 0;
        int recalledP1 = 0;
        int fallbackCount = 0;
        BigDecimal totalCost = BigDecimal.ZERO;
        List<Long> latenciesMs = new ArrayList<>();
        String modelLabel = properties.llmProvider();

        for (EvalCase c : cases) {
            String userMsg = "Ticket ID: " + c.externalTicketId() + "\n"
                    + "Vulnerable customer: " + c.vulnerableCustomer() + "\n"
                    + "Subject: " + c.subject() + "\n"
                    + "Body:\n" + c.body();

            TriageDecision decision = null;
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    ModelResult res = modelClient.classify(systemPrompt, userMsg);
                    modelLabel = res.modelName();
                    latenciesMs.add(res.latencyMs());
                    totalCost = totalCost.add(TicketRules.calculateCostUsd(
                            res.promptTokens(), res.completionTokens(),
                            properties.inputCostPer1kUsd(), properties.outputCostPer1kUsd()));
                    TriageDecision parsed = TriageOutputParser.parseAndValidate(res.rawJson(), objectMapper);
                    decision = TicketRules.applySafetyGuardrails(parsed, c.subject(), c.body(), c.vulnerableCustomer());
                    break;
                } catch (InvalidTriageOutputException | ModelUnavailableException ignored) {
                    // retry once
                }
            }
            if (decision == null) {
                fallbackCount++;
                decision = TicketRules.classifyWithKeywordRules(c.subject(), c.body(), c.vulnerableCustomer());
            }

            if (decision.category() == c.expectedCategory()) {
                categoryCorrect++;
            }
            if (c.expectedPriority() == TicketPriority.P1) {
                expectedP1++;
                if (decision.priority() == TicketPriority.P1) {
                    recalledP1++;
                }
            }
        }

        Collections.sort(latenciesMs);
        long p95Latency =
                latenciesMs.isEmpty() ? 0L : latenciesMs.get((int) Math.floor(0.95 * (latenciesMs.size() - 1)));
        double categoryAcc = (double) categoryCorrect / cases.size() * 100.0;
        double p1Rec = expectedP1 == 0 ? 100.0 : (double) recalledP1 / expectedP1 * 100.0;
        double fallbackRate = (double) fallbackCount / cases.size() * 100.0;
        BigDecimal avgCost = totalCost.divide(BigDecimal.valueOf(cases.size()), 6, RoundingMode.HALF_UP);

        System.out.printf(
                Locale.ROOT,
                "| %s | `%s` | %.1f%% (%d/%d) | %.1f%% (%d/%d) | %.1f%% | %d ms | $%s |%n",
                resource,
                modelLabel,
                categoryAcc,
                categoryCorrect,
                cases.size(),
                p1Rec,
                recalledP1,
                expectedP1,
                fallbackRate,
                p95Latency,
                avgCost);
        return p1Rec;
    }
}
