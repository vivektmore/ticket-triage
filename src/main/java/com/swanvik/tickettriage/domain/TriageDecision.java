package com.swanvik.tickettriage.domain;

public record TriageDecision(
        TicketCategory category,
        TicketPriority priority,
        CustomerSentiment sentiment,
        double confidence,
        String reasoning,
        String draftReply
) {
}
