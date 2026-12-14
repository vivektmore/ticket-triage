package com.swanvik.tickettriage.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class TicketRulesTest {

    @Test
    void vulnerableCustomerWithOutageIsAlwaysEscalatedToP1() {
        TriageDecision llmDecision = new TriageDecision(
                TicketCategory.SLOW_SPEED,
                TicketPriority.P3,
                CustomerSentiment.FRUSTRATED,
                0.85,
                "Customer reports connection issue.",
                "We will check your line.");

        TriageDecision guarded = TicketRules.applySafetyGuardrails(
                llmDecision, "No internet since morning", "Medical alert system cannot connect.", true);

        assertThat(guarded.category()).isEqualTo(TicketCategory.OUTAGE);
        assertThat(guarded.priority()).isEqualTo(TicketPriority.P1);
        assertThat(guarded.reasoning()).contains("Escalated to P1");
    }

    @Test
    void lowConfidenceDecisionRoutesToNeedsHumanQueue() {
        TriageDecision decision = new TriageDecision(
                TicketCategory.BILLING,
                TicketPriority.P3,
                CustomerSentiment.NEUTRAL,
                0.55,
                "Uncertain category.",
                "We are reviewing your ticket.");

        TeamQueue queue = TicketRules.routeToQueue(decision, 0.70, false);

        assertThat(queue).isEqualTo(TeamQueue.NEEDS_HUMAN);
        assertThat(TicketRules.resolveStatus(queue)).isEqualTo(TicketStatus.NEEDS_HUMAN);
    }

    @Test
    void fallbackDecisionRoutesDirectlyToCategoryQueue() {
        TriageDecision fallbackOutage =
                TicketRules.classifyWithKeywordRules("Internet is down", "Red light on fiber router", false);

        TeamQueue queue = TicketRules.routeToQueue(fallbackOutage, 0.95, true);

        assertThat(queue).isEqualTo(TeamQueue.NETWORK_OPS);
        assertThat(TicketRules.resolveStatus(queue)).isEqualTo(TicketStatus.TRIAGED);
    }

    @Test
    void keywordFallbackClassifiesAllCoreCategories() {
        assertThat(TicketRules.classifyWithKeywordRules("Internet is down", "Red light on router", false)
                        .category())
                .isEqualTo(TicketCategory.OUTAGE);
        assertThat(TicketRules.classifyWithKeywordRules("Double charge", "Charged twice on my invoice", false)
                        .category())
                .isEqualTo(TicketCategory.BILLING);
        assertThat(TicketRules.classifyWithKeywordRules("Slow speeds", "Constant buffering and 10 Mbps", false)
                        .category())
                .isEqualTo(TicketCategory.SLOW_SPEED);
        assertThat(TicketRules.classifyWithKeywordRules("High ping", "Latency spikes on calls", false)
                        .category())
                .isEqualTo(TicketCategory.SLOW_SPEED);
        assertThat(TicketRules.classifyWithKeywordRules(
                                "Moving house", "Need to transfer service to new address", false)
                        .category())
                .isEqualTo(TicketCategory.MOVING_HOUSE);
        assertThat(TicketRules.classifyWithKeywordRules("Cancel plan", "Please close my account", false)
                        .category())
                .isEqualTo(TicketCategory.CANCELLATION);
        assertThat(TicketRules.classifyWithKeywordRules("Router question", "How do I rename Wi-Fi?", false)
                        .category())
                .isEqualTo(TicketCategory.OTHER);
    }

    @Test
    void calculatesTokenCostAccurately() {
        BigDecimal cost = TicketRules.calculateCostUsd(1000, 500, 0.00015, 0.00060);
        assertThat(cost).isEqualByComparingTo("0.000450");
    }

    @Test
    void keywordFallbackCoversUrgentMovingSuspendedBillingVulnerableOtherAndSentiments() {
        TriageDecision urgentMove =
                TicketRules.classifyWithKeywordRules("Moving house tomorrow", "Urgent transfer service request", false);
        assertThat(urgentMove.category()).isEqualTo(TicketCategory.MOVING_HOUSE);
        assertThat(urgentMove.priority()).isEqualTo(TicketPriority.P2);
        assertThat(urgentMove.sentiment()).isEqualTo(CustomerSentiment.FRUSTRATED);

        TriageDecision suspendedBilling = TicketRules.classifyWithKeywordRules(
                "Account suspended", "Paid my invoice but line was cut off, unacceptable!", false);
        assertThat(suspendedBilling.category()).isEqualTo(TicketCategory.BILLING);
        assertThat(suspendedBilling.priority()).isEqualTo(TicketPriority.P2);
        assertThat(suspendedBilling.sentiment()).isEqualTo(CustomerSentiment.ANGRY);

        TriageDecision vulnerableOther = TicketRules.classifyWithKeywordRules(
                "General inquiry", "Thank you for helping with my router settings.", true);
        assertThat(vulnerableOther.category()).isEqualTo(TicketCategory.OTHER);
        assertThat(vulnerableOther.priority()).isEqualTo(TicketPriority.P2);
        assertThat(vulnerableOther.sentiment()).isEqualTo(CustomerSentiment.POSITIVE);

        TriageDecision nullSafe = TicketRules.classifyWithKeywordRules(null, null, false);
        assertThat(nullSafe.category()).isEqualTo(TicketCategory.OTHER);
        assertThat(nullSafe.priority()).isEqualTo(TicketPriority.P4);
    }

    @Test
    void guardrailDoesNotReEscalateAlreadyP1Outage() {
        TriageDecision p1Outage = new TriageDecision(
                TicketCategory.OUTAGE, TicketPriority.P1, CustomerSentiment.ANGRY, 0.95, "Line down.", "On it.");
        TriageDecision guarded = TicketRules.applySafetyGuardrails(p1Outage, "Outage", "No internet", true);
        assertThat(guarded).isEqualTo(p1Outage);
    }
}
