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
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * Offline evaluation of the keyword-rules baseline. {@link FakeTriageClient} answers with the keyword rules, so this
 * measures the fallback path and the P1 guardrail, not a language model. Runs in CI (mvn verify) without API keys.
 *
 * <p>The core set is gated. The hard set (paraphrased outages, misleading keywords, injection) is reported but not
 * gated: it shows where the rules fall short and a model is needed.
 */
class TriageEvalRunnerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void keywordBaselineOnCoreSetKeepsAccuracyAndP1Recall() throws Exception {
        Score score = evaluate("evals/tickets-60.json");

        assertThat(score.total()).isEqualTo(60);
        assertThat(score.categoryAccuracy()).isGreaterThanOrEqualTo(0.90);
        assertThat(score.p1Recall()).isEqualTo(1.0);
    }

    @Test
    void keywordBaselineOnHardSetIsReported() throws Exception {
        Score score = evaluate("evals/tickets-hard-20.json");

        assertThat(score.total()).isEqualTo(20);
        assertThat(score.expectedP1()).isPositive();
    }

    private Score evaluate(String resource) throws Exception {
        List<EvalCase> cases;
        try (InputStream is = new ClassPathResource(resource).getInputStream()) {
            cases = mapper.readValue(is, new TypeReference<>() {});
        }
        String systemPrompt = new ClassPathResource("prompts/triage-v1.txt").getContentAsString(StandardCharsets.UTF_8);
        TriageModelClient client = new FakeTriageClient();

        int categoryCorrect = 0;
        int expectedP1 = 0;
        int recalledP1 = 0;
        for (EvalCase c : cases) {
            String userMsg = "Ticket ID: " + c.externalTicketId() + "\n"
                    + "Vulnerable customer: " + c.vulnerableCustomer() + "\n"
                    + "Subject: " + c.subject() + "\n"
                    + "Body:\n" + c.body();

            ModelResult res = client.classify(systemPrompt, userMsg);
            TriageDecision parsed = TriageOutputParser.parseAndValidate(res.rawJson(), mapper);
            TriageDecision decision =
                    TicketRules.applySafetyGuardrails(parsed, c.subject(), c.body(), c.vulnerableCustomer());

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

        Score score = new Score(cases.size(), categoryCorrect, expectedP1, recalledP1);
        System.out.printf(
                Locale.ROOT,
                "EVAL SUMMARY (%s, keyword-rules baseline): category_accuracy=%.1f%% (%d/%d), p1_recall=%.1f%% (%d/%d)%n",
                resource,
                score.categoryAccuracy() * 100,
                categoryCorrect,
                cases.size(),
                score.p1Recall() * 100,
                recalledP1,
                expectedP1);
        return score;
    }

    private record Score(int total, int categoryCorrect, int expectedP1, int recalledP1) {
        double categoryAccuracy() {
            return (double) categoryCorrect / total;
        }

        double p1Recall() {
            return expectedP1 == 0 ? 1.0 : (double) recalledP1 / expectedP1;
        }
    }
}
