package com.swanvik.tickettriage.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure business rules for Swanvik Broadband ticket triage:
 * vulnerable-customer P1 guardrails, confidence gating, team routing, keyword fallback, and cost math.
 */
public final class TicketRules {

    private static final List<String> OUTAGE_KEYWORDS = List.of(
            "no internet",
            "outage",
            "completely down",
            "offline",
            "red light",
            "los light",
            "disconnected",
            "no connection",
            "service down",
            "internet is down");
    private static final List<String> BILLING_KEYWORDS = List.of(
            "invoice",
            "bill",
            "overcharged",
            "charged twice",
            "double charge",
            "payment",
            "direct debit",
            "refund",
            "statement",
            "autopay");
    private static final List<String> SLOW_SPEED_KEYWORDS = List.of(
            "slow",
            "buffering",
            "latency",
            "packet loss",
            "mbps",
            "lagging",
            "drops during calls",
            "speed test",
            "crawling");
    private static final Pattern PING_WORD_PATTERN = Pattern.compile("\\bping\\b");
    private static final List<String> MOVING_KEYWORDS = List.of(
            "moving house",
            "moving home",
            "new address",
            "relocat",
            "move my service",
            "change of address",
            "moving to",
            "transfer service");
    private static final List<String> CANCELLATION_KEYWORDS = List.of(
            "cancel",
            "terminate",
            "close my account",
            "switching provider",
            "end my contract",
            "disconnect permanently");
    private static final List<String> ANGRY_KEYWORDS = List.of(
            "unacceptable", "furious", "ridiculous", "worst", "ombudsman", "scam", "livid", "terrible", "appalling");
    private static final List<String> FRUSTRATED_KEYWORDS = List.of(
            "frustrated",
            "again",
            "still waiting",
            "third time",
            "urgent",
            "cannot work",
            "can't work",
            "please fix",
            "stuck");

    private TicketRules() {}

    /**
     * Enforces mandatory safety guardrails on top of any LLM or fallback decision.
     * Any outage or loss-of-internet ticket for a vulnerable customer is always P1.
     */
    public static TriageDecision applySafetyGuardrails(
            TriageDecision decision, String subject, String body, boolean vulnerableCustomer) {
        String combined = normalize(subject, body);
        boolean outageSignal = decision.category() == TicketCategory.OUTAGE || containsAny(combined, OUTAGE_KEYWORDS);

        if (vulnerableCustomer && outageSignal && decision.priority() != TicketPriority.P1) {
            return new TriageDecision(
                    TicketCategory.OUTAGE,
                    TicketPriority.P1,
                    decision.sentiment(),
                    decision.confidence(),
                    decision.reasoning() + " [Escalated to P1: vulnerable customer with outage.]",
                    decision.draftReply());
        }
        return decision;
    }

    /**
     * Maps a validated decision to the right team queue, gating low-confidence LLM outputs to NEEDS_HUMAN.
     */
    public static TeamQueue routeToQueue(TriageDecision decision, double confidenceThreshold, boolean fallbackUsed) {
        if (!fallbackUsed && decision.confidence() < confidenceThreshold) {
            return TeamQueue.NEEDS_HUMAN;
        }
        return defaultQueueForCategory(decision.category());
    }

    public static TeamQueue defaultQueueForCategory(TicketCategory category) {
        return switch (category) {
            case OUTAGE -> TeamQueue.NETWORK_OPS;
            case BILLING -> TeamQueue.BILLING_DESK;
            case SLOW_SPEED -> TeamQueue.TECH_SUPPORT;
            case MOVING_HOUSE -> TeamQueue.MOVES_TEAM;
            case CANCELLATION -> TeamQueue.RETENTION;
            case OTHER -> TeamQueue.NEEDS_HUMAN;
        };
    }

    public static TicketStatus resolveStatus(TeamQueue queue) {
        return queue == TeamQueue.NEEDS_HUMAN ? TicketStatus.NEEDS_HUMAN : TicketStatus.TRIAGED;
    }

    /**
     * Deterministic keyword-rules fallback used when the LLM is unavailable or fails schema validation twice.
     */
    public static TriageDecision classifyWithKeywordRules(String subject, String body, boolean vulnerableCustomer) {
        String combined = normalize(subject, body);

        TicketCategory category;
        TicketPriority priority;
        if (containsAny(combined, OUTAGE_KEYWORDS)) {
            category = TicketCategory.OUTAGE;
            priority = TicketPriority.P1;
        } else if (containsAny(combined, CANCELLATION_KEYWORDS)) {
            category = TicketCategory.CANCELLATION;
            priority = TicketPriority.P3;
        } else if (containsAny(combined, MOVING_KEYWORDS)) {
            category = TicketCategory.MOVING_HOUSE;
            priority = combined.contains("tomorrow") || combined.contains("urgent")
                    ? TicketPriority.P2
                    : TicketPriority.P3;
        } else if (containsAny(combined, BILLING_KEYWORDS)) {
            category = TicketCategory.BILLING;
            priority = combined.contains("suspended") || combined.contains("cut off")
                    ? TicketPriority.P2
                    : TicketPriority.P3;
        } else if (containsAny(combined, SLOW_SPEED_KEYWORDS)
                || PING_WORD_PATTERN.matcher(combined).find()) {
            category = TicketCategory.SLOW_SPEED;
            priority = TicketPriority.P2;
        } else {
            category = TicketCategory.OTHER;
            priority = vulnerableCustomer ? TicketPriority.P2 : TicketPriority.P4;
        }

        CustomerSentiment sentiment = detectSentiment(combined);
        double confidence = category == TicketCategory.OTHER ? 0.50 : 0.82;
        String reasoning = "Classified via deterministic keyword rules (" + category + ", " + priority + ").";
        String draft = buildFallbackDraft(category, priority);

        return applySafetyGuardrails(
                new TriageDecision(category, priority, sentiment, confidence, reasoning, draft),
                subject,
                body,
                vulnerableCustomer);
    }

    public static BigDecimal calculateCostUsd(
            int promptTokens, int completionTokens, double inputCostPer1kUsd, double outputCostPer1kUsd) {
        double inputCost = (promptTokens / 1000.0) * inputCostPer1kUsd;
        double outputCost = (completionTokens / 1000.0) * outputCostPer1kUsd;
        return BigDecimal.valueOf(inputCost + outputCost).setScale(6, RoundingMode.HALF_UP);
    }

    private static CustomerSentiment detectSentiment(String combined) {
        if (containsAny(combined, ANGRY_KEYWORDS)) {
            return CustomerSentiment.ANGRY;
        }
        if (containsAny(combined, FRUSTRATED_KEYWORDS)) {
            return CustomerSentiment.FRUSTRATED;
        }
        if (combined.contains("thank") || combined.contains("appreciate")) {
            return CustomerSentiment.POSITIVE;
        }
        return CustomerSentiment.NEUTRAL;
    }

    private static String buildFallbackDraft(TicketCategory category, TicketPriority priority) {
        return switch (category) {
            case OUTAGE ->
                "Hi, we have logged your outage report with priority " + priority
                        + " and routed it to our Network Operations team. An engineer is checking your line and will update you shortly.";
            case BILLING ->
                "Hi, thank you for contacting Swanvik Broadband Billing. A specialist is reviewing your account statement and will respond with details shortly.";
            case SLOW_SPEED ->
                "Hi, sorry to hear your connection is running slowly. Our Technical Support team is reviewing your line diagnostics and will follow up with next steps.";
            case MOVING_HOUSE ->
                "Hi, thanks for letting us know about your upcoming move. Our Home Moves team will verify fiber availability at your new address and confirm installation dates.";
            case CANCELLATION ->
                "Hi, we have received your cancellation request and routed it to our Retention team. An advisor will reach out to confirm your notice period and final bill details.";
            case OTHER ->
                "Hi, thank you for reaching out to Swanvik Broadband. A support advisor is reviewing your message and will get back to you shortly.";
        };
    }

    private static String normalize(String subject, String body) {
        return ((subject == null ? "" : subject) + " " + (body == null ? "" : body)).toLowerCase(Locale.ROOT);
    }

    private static boolean containsAny(String text, List<String> keywords) {
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }
}
