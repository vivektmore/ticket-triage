package com.swanvik.tickettriage.web.dto;

import com.swanvik.tickettriage.domain.AuditOutcome;
import com.swanvik.tickettriage.persistence.TriageAuditEntity;
import java.math.BigDecimal;
import java.time.Instant;

public record AuditEntryResponse(
        int attemptNumber,
        String actor,
        String promptVersion,
        AuditOutcome outcome,
        boolean fallbackUsed,
        long latencyMs,
        int promptTokens,
        int completionTokens,
        BigDecimal costUsd,
        String detail,
        Instant createdAt
) {
    public static AuditEntryResponse from(TriageAuditEntity e) {
        return new AuditEntryResponse(
                e.getAttemptNumber(),
                e.getActor(),
                e.getPromptVersion(),
                e.getOutcome(),
                e.isFallbackUsed(),
                e.getLatencyMs(),
                e.getPromptTokens(),
                e.getCompletionTokens(),
                e.getCostUsd(),
                e.getDetail(),
                e.getCreatedAt()
        );
    }
}
