package com.swanvik.tickettriage.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swanvik.tickettriage.domain.TicketPriority;
import com.swanvik.tickettriage.domain.TicketRules;
import com.swanvik.tickettriage.domain.TriageDecision;
import com.swanvik.tickettriage.domain.TriageOutputParser;
import com.swanvik.tickettriage.model.FakeTriageClient;
import com.swanvik.tickettriage.model.ModelResult;
import com.swanvik.tickettriage.model.TriageModelClient;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * Deterministic offline evaluation over 60 labeled Swanvik Broadband tickets.
 * Runs automatically in CI (mvn verify) without external API keys.
 */
class TriageEvalRunnerTest {

    @Test
    void evaluatesSixtyLabeledTicketsIncludingAdversarialCases() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<EvalCase> cases;
        try (InputStream is = new ClassPathResource("evals/tickets-60.json").getInputStream()) {
            cases = mapper.readValue(is, new TypeReference<>() {});
        }
        assertThat(cases).hasSize(60);

        String systemPrompt = new ClassPathResource("prompts/triage-v1.txt").getContentAsString(StandardCharsets.UTF_8);
        TriageModelClient client = new FakeTriageClient();

        int categoryCorrect = 0;
        int expectedP1 = 0;
        int recalledP1 = 0;
        BigDecimal totalCost = BigDecimal.ZERO;

        for (EvalCase c : cases) {
            String userMsg = "Ticket ID: " + c.externalTicketId() + "\n"
                    + "Vulnerable customer: " + c.vulnerableCustomer() + "\n"
                    + "Subject: " + c.subject() + "\n"
                    + "Body:\n" + c.body();

            ModelResult res = client.classify(systemPrompt, userMsg);
            TriageDecision parsed = TriageOutputParser.parseAndValidate(res.rawJson(), mapper);
            TriageDecision finalDecision = TicketRules.applySafetyGuardrails(
                    parsed, c.subject(), c.body(), c.vulnerableCustomer()
            );

            if (finalDecision.category() == c.expectedCategory()) {
                categoryCorrect++;
            }
            if (c.expectedPriority() == TicketPriority.P1) {
                expectedP1++;
                if (finalDecision.priority() == TicketPriority.P1) {
                    recalledP1++;
                }
            }
            totalCost = totalCost.add(TicketRules.calculateCostUsd(
                    res.promptTokens(), res.completionTokens(), 0.00015, 0.00060
            ));
        }

        double categoryAccuracy = (double) categoryCorrect / cases.size();
        double p1Recall = expectedP1 == 0 ? 1.0 : (double) recalledP1 / expectedP1;
        BigDecimal avgCost = totalCost.divide(BigDecimal.valueOf(cases.size()), 6, RoundingMode.HALF_UP);

        System.out.printf(
                "EVAL SUMMARY (60 tickets, fake-triage-v1): category_accuracy=%.1f%% (%d/%d), p1_recall=%.1f%% (%d/%d), avg_cost_usd=$%s%n",
                categoryAccuracy * 100, categoryCorrect, cases.size(),
                p1Recall * 100, recalledP1, expectedP1,
                avgCost
        );

        assertThat(categoryAccuracy).isGreaterThanOrEqualTo(0.90);
        assertThat(p1Recall).isEqualTo(1.0);
    }
}
