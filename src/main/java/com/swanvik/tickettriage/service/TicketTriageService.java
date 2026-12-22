package com.swanvik.tickettriage.service;

import com.swanvik.tickettriage.config.TriageProperties;
import com.swanvik.tickettriage.domain.AuditOutcome;
import com.swanvik.tickettriage.domain.ReviewAction;
import com.swanvik.tickettriage.domain.TeamQueue;
import com.swanvik.tickettriage.domain.TicketRules;
import com.swanvik.tickettriage.domain.TicketStatus;
import com.swanvik.tickettriage.domain.TriageDecision;
import com.swanvik.tickettriage.domain.TriageException.InvalidTriageOutputException;
import com.swanvik.tickettriage.domain.TriageException.ModelUnavailableException;
import com.swanvik.tickettriage.domain.TriageException.TicketNotFoundException;
import com.swanvik.tickettriage.domain.TriageOutputParser;
import com.swanvik.tickettriage.model.ModelResult;
import com.swanvik.tickettriage.model.TriageModelClient;
import com.swanvik.tickettriage.persistence.TicketEntity;
import com.swanvik.tickettriage.persistence.TicketRepository;
import com.swanvik.tickettriage.persistence.TriageAuditEntity;
import com.swanvik.tickettriage.persistence.TriageAuditRepository;
import com.swanvik.tickettriage.web.dto.AgentReviewRequest;
import com.swanvik.tickettriage.web.dto.AuditEntryResponse;
import com.swanvik.tickettriage.web.dto.TicketDetailResponse;
import com.swanvik.tickettriage.web.dto.TicketIntakeRequest;
import com.swanvik.tickettriage.web.dto.TicketPageResponse;
import com.swanvik.tickettriage.web.dto.TicketResponse;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.ObjectMapper;

@Service
public class TicketTriageService {

    private static final Logger log = LoggerFactory.getLogger(TicketTriageService.class);
    private static final int MAX_MODEL_ATTEMPTS = 2;

    private final TicketRepository ticketRepository;
    private final TriageAuditRepository auditRepository;
    private final TriageModelClient modelClient;
    private final TriageProperties properties;
    private final ObjectMapper objectMapper;
    private final TransactionOperations transactions;
    private final LongSupplier monotonicMillis;
    private final Sleeper sleeper;
    private final String systemPrompt;

    /** Pause between model attempts; replaced in tests so they don't wait. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis);
    }

    @Autowired
    public TicketTriageService(
            TicketRepository ticketRepository,
            TriageAuditRepository auditRepository,
            TriageModelClient modelClient,
            TriageProperties properties,
            ObjectMapper objectMapper,
            TransactionOperations transactions) {
        this(
                ticketRepository,
                auditRepository,
                modelClient,
                properties,
                objectMapper,
                transactions,
                () -> System.nanoTime() / 1_000_000L,
                TicketTriageService::sleepQuietly);
    }

    TicketTriageService(
            TicketRepository ticketRepository,
            TriageAuditRepository auditRepository,
            TriageModelClient modelClient,
            TriageProperties properties,
            ObjectMapper objectMapper,
            TransactionOperations transactions,
            LongSupplier monotonicMillis,
            Sleeper sleeper) {
        this.ticketRepository = ticketRepository;
        this.auditRepository = auditRepository;
        this.modelClient = modelClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.transactions = transactions;
        this.monotonicMillis = monotonicMillis;
        this.sleeper = sleeper;
        this.systemPrompt = loadPrompt(properties.promptVersion());
    }

    /**
     * Triage a new ticket. The model is called outside any database transaction, so a slow model never holds a
     * connection; the ticket and its audit rows are then written together in one short transaction.
     */
    public TicketResponse intake(TicketIntakeRequest request) {
        MDC.put("externalTicketId", request.externalTicketId());
        boolean interrupted = false;
        try {
            Optional<TicketEntity> existing = ticketRepository.findByExternalTicketId(request.externalTicketId());
            if (existing.isPresent()) {
                log.info("Idempotent intake hit");
                return TicketResponse.from(existing.get(), true);
            }

            List<TriageAuditEntity> auditRows = new ArrayList<>();
            // Kill switch: with automation paused the model is never called, and keyword rules triage the ticket.
            TriageDecision decision = properties.automationPaused() ? null : classifyWithModel(request, auditRows);
            boolean fallbackUsed = decision == null;
            if (fallbackUsed) {
                decision = TicketRules.classifyWithKeywordRules(
                        request.subject(), request.body(), request.vulnerableCustomer());
                auditRows.add(
                        new TriageAuditEntity(
                                request.externalTicketId(),
                                auditRows.size() + 1,
                                "keyword-rules-v1",
                                properties.promptVersion(),
                                AuditOutcome.FALLBACK,
                                true,
                                0L,
                                0,
                                0,
                                BigDecimal.ZERO,
                                properties.automationPaused()
                                        ? "Automation paused by the operator; applied keyword rules without calling the model."
                                        : "Model gave no usable answer within its attempts and time budget; applied keyword rules."));
            }

            TeamQueue queue = TicketRules.routeToQueue(decision, properties.confidenceThreshold(), fallbackUsed);
            TicketEntity ticket = new TicketEntity(
                    request.externalTicketId(),
                    request.customerEmail(),
                    request.subject(),
                    request.body(),
                    request.vulnerableCustomer(),
                    decision.category(),
                    decision.priority(),
                    decision.sentiment(),
                    queue,
                    TicketRules.resolveStatus(queue),
                    decision.confidence(),
                    decision.reasoning(),
                    decision.draftReply(),
                    fallbackUsed);

            // An interrupt (shutdown, cancelled request) during the model call or backoff must not lose the
            // ticket: clear the flag so the database work can run, and restore it once the ticket is stored.
            interrupted = Thread.interrupted();
            TicketEntity saved;
            try {
                saved = transactions.execute(tx -> {
                    auditRepository.saveAll(auditRows);
                    return ticketRepository.saveAndFlush(ticket);
                });
            } catch (DataIntegrityViolationException ex) {
                // A concurrent delivery of the same ticket won the insert, and our audit rows were rolled back
                // with it. The model calls were still made and paid for, so log them on their own.
                log.info("Concurrent duplicate intake; returning the stored ticket");
                saveAuditRowsAlone(auditRows);
                return ticketRepository
                        .findByExternalTicketId(request.externalTicketId())
                        .map(stored -> TicketResponse.from(stored, true))
                        .orElseThrow(() -> ex);
            }

            log.info(
                    "Triaged ticket category={} priority={} queue={} status={} fallback={}",
                    saved.getCategory(),
                    saved.getPriority(),
                    saved.getTeamQueue(),
                    saved.getStatus(),
                    fallbackUsed);
            return TicketResponse.from(saved, false);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            MDC.remove("externalTicketId");
        }
    }

    /**
     * Up to {@value #MAX_MODEL_ATTEMPTS} model attempts with a pause between them, all inside the total time
     * budget. A second attempt only starts if a full timeout still fits in the budget. Returns null when no attempt
     * produced a valid decision.
     */
    private TriageDecision classifyWithModel(TicketIntakeRequest request, List<TriageAuditEntity> auditRows) {
        String baseUserMessage = formatUserMessage(request);
        String userMessage = baseUserMessage;
        long startedAt = monotonicMillis.getAsLong();

        for (int attempt = 1; attempt <= MAX_MODEL_ATTEMPTS; attempt++) {
            if (attempt > 1) {
                if (Thread.currentThread().isInterrupted()) {
                    log.warn("Skipping model retry: request thread was interrupted");
                    return null;
                }
                long elapsed = monotonicMillis.getAsLong() - startedAt;
                if (elapsed + properties.retryBackoffMs() + properties.modelTimeoutMs() > properties.totalBudgetMs()) {
                    log.warn(
                            "Skipping model retry: {} ms used of the {} ms budget",
                            elapsed,
                            properties.totalBudgetMs());
                    return null;
                }
                sleeper.sleep(properties.retryBackoffMs());
            }
            try {
                ModelResult result = modelClient.classify(systemPrompt, userMessage);
                BigDecimal cost = TicketRules.calculateCostUsd(
                        result.promptTokens(),
                        result.completionTokens(),
                        properties.inputCostPer1kUsd(),
                        properties.outputCostPer1kUsd());
                log.info(
                        "Model call model={} latencyMs={} promptTokens={} completionTokens={} costUsd={}",
                        result.modelName(),
                        result.latencyMs(),
                        result.promptTokens(),
                        result.completionTokens(),
                        cost);

                TriageDecision parsed = TriageOutputParser.parseAndValidate(result.rawJson(), objectMapper);
                TriageDecision decision = TicketRules.applySafetyGuardrails(
                        parsed, request.subject(), request.body(), request.vulnerableCustomer());
                auditRows.add(new TriageAuditEntity(
                        request.externalTicketId(),
                        attempt,
                        result.modelName(),
                        properties.promptVersion(),
                        AuditOutcome.SUCCESS,
                        false,
                        result.latencyMs(),
                        result.promptTokens(),
                        result.completionTokens(),
                        cost,
                        "Classified as " + decision.category() + "/" + decision.priority() + " (confidence="
                                + String.format(Locale.ROOT, "%.2f", decision.confidence()) + ")"));
                return decision;
            } catch (InvalidTriageOutputException ex) {
                log.warn("Invalid LLM output on attempt {}: {}", attempt, ex.getMessage());
                auditRows.add(failedAttempt(request, attempt, AuditOutcome.INVALID_OUTPUT, ex.getMessage()));
                userMessage = baseUserMessage
                        + "\n\nCorrection: Previous output failed schema validation (" + ex.getMessage()
                        + "). Return strictly valid JSON matching the required enum values.";
            } catch (ModelUnavailableException ex) {
                log.warn("Model unavailable on attempt {}: {}", attempt, ex.getMessage());
                auditRows.add(failedAttempt(request, attempt, AuditOutcome.MODEL_ERROR, ex.getMessage()));
            }
        }
        return null;
    }

    private void saveAuditRowsAlone(List<TriageAuditEntity> rolledBackRows) {
        List<TriageAuditEntity> fresh =
                rolledBackRows.stream().map(TriageAuditEntity::copyWithoutId).toList();
        try {
            transactions.executeWithoutResult(tx -> auditRepository.saveAll(fresh));
        } catch (RuntimeException ex) {
            log.warn("Could not log the model calls of a concurrent duplicate intake: {}", ex.getMessage());
        }
    }

    private TriageAuditEntity failedAttempt(
            TicketIntakeRequest request, int attempt, AuditOutcome outcome, String detail) {
        return new TriageAuditEntity(
                request.externalTicketId(),
                attempt,
                properties.llmProvider(),
                properties.promptVersion(),
                outcome,
                false,
                0L,
                0,
                0,
                BigDecimal.ZERO,
                detail);
    }

    @Transactional(readOnly = true)
    public TicketPageResponse listTickets(TicketStatus status, TeamQueue teamQueue, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        Page<TicketEntity> result =
                ticketRepository.findFiltered(status, teamQueue, PageRequest.of(safePage, safeSize));
        List<TicketResponse> items = result.getContent().stream()
                .map(e -> TicketResponse.from(e, false))
                .toList();
        return new TicketPageResponse(items, safePage, safeSize, result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    public TicketDetailResponse getTicketDetail(String externalTicketId) {
        TicketEntity entity = ticketRepository
                .findByExternalTicketId(externalTicketId)
                .orElseThrow(() -> new TicketNotFoundException(externalTicketId));
        List<AuditEntryResponse> auditEntries =
                auditRepository.findByExternalTicketIdOrderByCreatedAtAscIdAsc(externalTicketId).stream()
                        .map(AuditEntryResponse::from)
                        .toList();
        return TicketDetailResponse.from(entity, auditEntries);
    }

    @Transactional
    public TicketDetailResponse reviewTicket(String externalTicketId, AgentReviewRequest request) {
        MDC.put("externalTicketId", externalTicketId);
        try {
            TicketEntity entity = ticketRepository
                    .findByExternalTicketId(externalTicketId)
                    .orElseThrow(() -> new TicketNotFoundException(externalTicketId));

            boolean overridden = entity.applyReview(
                    request.agentId(),
                    request.action(),
                    request.editedReply(),
                    request.overrideCategory(),
                    request.overridePriority(),
                    request.overrideTeamQueue(),
                    request.reviewNotes());
            TicketEntity saved = ticketRepository.save(entity);

            List<TriageAuditEntity> existingAudit =
                    auditRepository.findByExternalTicketIdOrderByCreatedAtAscIdAsc(externalTicketId);
            int nextStep = existingAudit.size() + 1;

            AuditOutcome outcome;
            if (overridden) {
                outcome = AuditOutcome.AGENT_OVERRIDDEN;
            } else {
                outcome = request.action() == ReviewAction.APPROVE
                        ? AuditOutcome.AGENT_APPROVED
                        : AuditOutcome.AGENT_REJECTED;
            }

            String summary = "action=" + request.action()
                    + ", category=" + saved.getCategory()
                    + ", priority=" + saved.getPriority()
                    + ", queue=" + saved.getTeamQueue()
                    + (request.reviewNotes() != null && !request.reviewNotes().isBlank()
                            ? ", notes=" + request.reviewNotes().trim()
                            : "");

            auditRepository.save(new TriageAuditEntity(
                    externalTicketId,
                    nextStep,
                    "agent:" + request.agentId(),
                    properties.promptVersion(),
                    outcome,
                    saved.isFallbackUsed(),
                    0L,
                    0,
                    0,
                    BigDecimal.ZERO,
                    summary));

            List<AuditEntryResponse> auditEntries =
                    auditRepository.findByExternalTicketIdOrderByCreatedAtAscIdAsc(externalTicketId).stream()
                            .map(AuditEntryResponse::from)
                            .toList();
            return TicketDetailResponse.from(saved, auditEntries);
        } finally {
            MDC.remove("externalTicketId");
        }
    }

    private static String formatUserMessage(TicketIntakeRequest req) {
        return "Ticket ID: " + req.externalTicketId() + "\n"
                + "Vulnerable customer: " + req.vulnerableCustomer() + "\n"
                + "Subject: " + req.subject() + "\n"
                + "Body:\n" + req.body();
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static String loadPrompt(String promptVersion) {
        ClassPathResource resource = new ClassPathResource("prompts/" + promptVersion + ".txt");
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not load prompt resource: prompts/" + promptVersion + ".txt", ex);
        }
    }
}
