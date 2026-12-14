package com.swanvik.tickettriage.persistence;

import com.swanvik.tickettriage.domain.AuditOutcome;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "triage_audit_log")
public class TriageAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "external_ticket_id", nullable = false, length = 128)
    private String externalTicketId;

    @Column(name = "attempt_number", nullable = false)
    private int attemptNumber;

    @Column(nullable = false, length = 128)
    private String actor;

    @Column(name = "prompt_version", nullable = false, length = 64)
    private String promptVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private AuditOutcome outcome;

    @Column(name = "fallback_used", nullable = false)
    private boolean fallbackUsed;

    @Column(name = "latency_ms", nullable = false)
    private long latencyMs;

    @Column(name = "prompt_tokens", nullable = false)
    private int promptTokens;

    @Column(name = "completion_tokens", nullable = false)
    private int completionTokens;

    @Column(name = "cost_usd", nullable = false, precision = 12, scale = 6)
    private BigDecimal costUsd;

    @Column(columnDefinition = "TEXT")
    private String detail;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected TriageAuditEntity() {}

    public TriageAuditEntity(
            String externalTicketId,
            int attemptNumber,
            String actor,
            String promptVersion,
            AuditOutcome outcome,
            boolean fallbackUsed,
            long latencyMs,
            int promptTokens,
            int completionTokens,
            BigDecimal costUsd,
            String detail) {
        this.externalTicketId = externalTicketId;
        this.attemptNumber = attemptNumber;
        this.actor = actor;
        this.promptVersion = promptVersion;
        this.outcome = outcome;
        this.fallbackUsed = fallbackUsed;
        this.latencyMs = latencyMs;
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.costUsd = costUsd;
        this.detail = detail;
        this.createdAt = Instant.now();
    }

    /** A new, unsaved row with the same content; used when an earlier insert of this row was rolled back. */
    public TriageAuditEntity copyWithoutId() {
        return new TriageAuditEntity(
                externalTicketId,
                attemptNumber,
                actor,
                promptVersion,
                outcome,
                fallbackUsed,
                latencyMs,
                promptTokens,
                completionTokens,
                costUsd,
                detail);
    }

    public Long getId() {
        return id;
    }

    public String getExternalTicketId() {
        return externalTicketId;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    public String getActor() {
        return actor;
    }

    public String getPromptVersion() {
        return promptVersion;
    }

    public AuditOutcome getOutcome() {
        return outcome;
    }

    public boolean isFallbackUsed() {
        return fallbackUsed;
    }

    public long getLatencyMs() {
        return latencyMs;
    }

    public int getPromptTokens() {
        return promptTokens;
    }

    public int getCompletionTokens() {
        return completionTokens;
    }

    public BigDecimal getCostUsd() {
        return costUsd;
    }

    public String getDetail() {
        return detail;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
