package com.swanvik.tickettriage.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.swanvik.tickettriage.domain.TriageException.InvalidTriageOutputException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class TriageOutputParserTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void parsesValidJsonWrappedInMarkdownFences() {
        String raw = """
                ```json
                {
                  "category": "outage",
                  "priority": "P1",
                  "sentiment": "FRUSTRATED",
                  "confidence": 0.94,
                  "reasoning": "Complete loss of fiber connection.",
                  "draftReply": "We have logged your outage with Network Operations."
                }
                ```
                """;

        TriageDecision decision = TriageOutputParser.parseAndValidate(raw, objectMapper);

        assertThat(decision.category()).isEqualTo(TicketCategory.OUTAGE);
        assertThat(decision.priority()).isEqualTo(TicketPriority.P1);
        assertThat(decision.confidence()).isEqualTo(0.94);
    }

    @Test
    void acceptsTextAfterTheJsonObject() {
        String raw =
                "{\"category\":\"BILLING\",\"priority\":\"P3\",\"sentiment\":\"NEUTRAL\",\"confidence\":0.9,\"reasoning\":\"x\",\"draftReply\":\"y\"}\nLet me know if you need more.";

        TriageDecision decision = TriageOutputParser.parseAndValidate(raw, objectMapper);

        assertThat(decision.category()).isEqualTo(TicketCategory.BILLING);
    }

    @Test
    void rejectsInvalidEnumValue() {
        String raw =
                "{\"category\":\"UNKNOWN_CAT\",\"priority\":\"P1\",\"sentiment\":\"NEUTRAL\",\"confidence\":0.9,\"reasoning\":\"x\",\"draftReply\":\"y\"}";

        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate(raw, objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class)
                .hasMessageContaining("category");
    }

    @Test
    void rejectsOutOfRangeConfidence() {
        String raw =
                "{\"category\":\"BILLING\",\"priority\":\"P3\",\"sentiment\":\"NEUTRAL\",\"confidence\":1.5,\"reasoning\":\"x\",\"draftReply\":\"y\"}";

        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate(raw, objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class)
                .hasMessageContaining("confidence");
    }

    @Test
    void rejectsNonJsonTextAndEmptyResponses() {
        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate("Sorry, I cannot help.", objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class);
        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate("   ", objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class);
        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate(null, objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class);
    }

    @Test
    void rejectsNonObjectJsonInvalidConfidenceTypeAndBlankOrLongFields() {
        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate("[\"OUTAGE\"]", objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class)
                .hasMessageContaining("JSON object");

        String stringConfidence =
                "{\"category\":\"BILLING\",\"priority\":\"P3\",\"sentiment\":\"NEUTRAL\",\"confidence\":\"high\",\"reasoning\":\"x\",\"draftReply\":\"y\"}";
        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate(stringConfidence, objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class)
                .hasMessageContaining("number");

        String negativeConfidence =
                "{\"category\":\"BILLING\",\"priority\":\"P3\",\"sentiment\":\"NEUTRAL\",\"confidence\":-0.1,\"reasoning\":\"x\",\"draftReply\":\"y\"}";
        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate(negativeConfidence, objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class)
                .hasMessageContaining("0.0 and 1.0");

        String blankReasoning =
                "{\"category\":\"BILLING\",\"priority\":\"P3\",\"sentiment\":\"NEUTRAL\",\"confidence\":0.8,\"reasoning\":\"   \",\"draftReply\":\"y\"}";
        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate(blankReasoning, objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class)
                .hasMessageContaining("reasoning");

        String unclosedFence = "```json\n{\"category\":\"BILLING\"";
        assertThatThrownBy(() -> TriageOutputParser.parseAndValidate(unclosedFence, objectMapper))
                .isInstanceOf(InvalidTriageOutputException.class);

        String longReasoning = "r".repeat(600);
        String validLong = String.format(
                "{\"category\":\"OTHER\",\"priority\":\"P4\",\"sentiment\":\"POSITIVE\",\"confidence\":0.85,\"reasoning\":\"%s\",\"draftReply\":\"Thanks\"}",
                longReasoning);
        TriageDecision decision = TriageOutputParser.parseAndValidate(validLong, objectMapper);
        assertThat(decision.reasoning()).hasSize(500);
    }
}
