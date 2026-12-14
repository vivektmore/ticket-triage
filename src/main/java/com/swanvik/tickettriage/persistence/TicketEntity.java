package com.swanvik.tickettriage.persistence;

import com.swanvik.tickettriage.domain.CustomerSentiment;
import com.swanvik.tickettriage.domain.ReviewAction;
import com.swanvik.tickettriage.domain.TeamQueue;
import com.swanvik.tickettriage.domain.TicketCategory;
import com.swanvik.tickettriage.domain.TicketPriority;
import com.swanvik.tickettriage.domain.TicketRules;
import com.swanvik.tickettriage.domain.TicketStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "tickets")
public class TicketEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "external_ticket_id", nullable = false, unique = true, length = 128)
    private String externalTicketId;

    @Column(name = "customer_email", nullable = false, length = 255)
    private String customerEmail;

    @Column(nullable = false, length = 255)
    private String subject;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String body;

    @Column(name = "vulnerable_customer", nullable = false)
    private boolean vulnerableCustomer;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private TicketCategory category;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private TicketPriority priority;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private CustomerSentiment sentiment;

    @Enumerated(EnumType.STRING)
    @Column(name = "team_queue", nullable = false, length = 32)
    private TeamQueue teamQueue;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private TicketStatus status;

    @Column(nullable = false)
    private double confidence;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reasoning;

    @Column(name = "draft_reply", nullable = false, columnDefinition = "TEXT")
    private String draftReply;

    @Column(name = "fallback_used", nullable = false)
    private boolean fallbackUsed;

    @Column(name = "reviewed_by", length = 128)
    private String reviewedBy;

    @Column(name = "review_notes", columnDefinition = "TEXT")
    private String reviewNotes;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected TicketEntity() {}

    public TicketEntity(
            String externalTicketId,
            String customerEmail,
            String subject,
            String body,
            boolean vulnerableCustomer,
            TicketCategory category,
            TicketPriority priority,
            CustomerSentiment sentiment,
            TeamQueue teamQueue,
            TicketStatus status,
            double confidence,
            String reasoning,
            String draftReply,
            boolean fallbackUsed) {
        Instant now = Instant.now();
        this.externalTicketId = externalTicketId;
        this.customerEmail = customerEmail;
        this.subject = subject;
        this.body = body;
        this.vulnerableCustomer = vulnerableCustomer;
        this.category = category;
        this.priority = priority;
        this.sentiment = sentiment;
        this.teamQueue = teamQueue;
        this.status = status;
        this.confidence = confidence;
        this.reasoning = reasoning;
        this.draftReply = draftReply;
        this.fallbackUsed = fallbackUsed;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /**
     * Applies an agent review decision and optional category/priority/queue overrides.
     *
     * @return true if any triage classification field was overridden by the agent
     */
    public boolean applyReview(
            String agentId,
            ReviewAction action,
            String editedReply,
            TicketCategory overrideCategory,
            TicketPriority overridePriority,
            TeamQueue overrideTeamQueue,
            String notes) {
        boolean overridden = false;
        if (overrideCategory != null && overrideCategory != this.category) {
            this.category = overrideCategory;
            overridden = true;
            if (overrideTeamQueue == null) {
                this.teamQueue = TicketRules.defaultQueueForCategory(overrideCategory);
            }
        }
        if (overridePriority != null && overridePriority != this.priority) {
            this.priority = overridePriority;
            overridden = true;
        }
        if (overrideTeamQueue != null && overrideTeamQueue != this.teamQueue) {
            this.teamQueue = overrideTeamQueue;
            overridden = true;
        }
        if (editedReply != null && !editedReply.isBlank()) {
            this.draftReply = editedReply.trim();
        }
        this.reviewedBy = agentId;
        this.reviewNotes = (notes != null && !notes.isBlank()) ? notes.trim() : null;
        this.reviewedAt = Instant.now();
        this.status = action == ReviewAction.APPROVE ? TicketStatus.APPROVED : TicketStatus.REJECTED;
        this.updatedAt = this.reviewedAt;
        return overridden;
    }

    public Long getId() {
        return id;
    }

    public String getExternalTicketId() {
        return externalTicketId;
    }

    public String getCustomerEmail() {
        return customerEmail;
    }

    public String getSubject() {
        return subject;
    }

    public String getBody() {
        return body;
    }

    public boolean isVulnerableCustomer() {
        return vulnerableCustomer;
    }

    public TicketCategory getCategory() {
        return category;
    }

    public TicketPriority getPriority() {
        return priority;
    }

    public CustomerSentiment getSentiment() {
        return sentiment;
    }

    public TeamQueue getTeamQueue() {
        return teamQueue;
    }

    public TicketStatus getStatus() {
        return status;
    }

    public double getConfidence() {
        return confidence;
    }

    public String getReasoning() {
        return reasoning;
    }

    public String getDraftReply() {
        return draftReply;
    }

    public boolean isFallbackUsed() {
        return fallbackUsed;
    }

    public String getReviewedBy() {
        return reviewedBy;
    }

    public String getReviewNotes() {
        return reviewNotes;
    }

    public Instant getReviewedAt() {
        return reviewedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
