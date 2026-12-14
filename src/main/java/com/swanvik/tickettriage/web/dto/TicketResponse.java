package com.swanvik.tickettriage.web.dto;

import com.swanvik.tickettriage.domain.CustomerSentiment;
import com.swanvik.tickettriage.domain.TeamQueue;
import com.swanvik.tickettriage.domain.TicketCategory;
import com.swanvik.tickettriage.domain.TicketPriority;
import com.swanvik.tickettriage.domain.TicketStatus;
import com.swanvik.tickettriage.persistence.TicketEntity;
import java.time.Instant;

public record TicketResponse(
        String externalTicketId,
        String customerEmail,
        String subject,
        boolean vulnerableCustomer,
        TicketCategory category,
        TicketPriority priority,
        CustomerSentiment sentiment,
        TeamQueue teamQueue,
        TicketStatus status,
        double confidence,
        String reasoning,
        String draftReply,
        boolean fallbackUsed,
        boolean duplicateIntake,
        String reviewedBy,
        String reviewNotes,
        Instant reviewedAt,
        Instant createdAt
) {
    public static TicketResponse from(TicketEntity e, boolean duplicateIntake) {
        return new TicketResponse(
                e.getExternalTicketId(),
                e.getCustomerEmail(),
                e.getSubject(),
                e.isVulnerableCustomer(),
                e.getCategory(),
                e.getPriority(),
                e.getSentiment(),
                e.getTeamQueue(),
                e.getStatus(),
                e.getConfidence(),
                e.getReasoning(),
                e.getDraftReply(),
                e.isFallbackUsed(),
                duplicateIntake,
                e.getReviewedBy(),
                e.getReviewNotes(),
                e.getReviewedAt(),
                e.getCreatedAt()
        );
    }
}
