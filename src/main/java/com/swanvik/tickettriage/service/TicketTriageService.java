package com.swanvik.tickettriage.service;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TicketTriageService {

    private static final Logger log = LoggerFactory.getLogger(TicketTriageService.class);
    private static final int MAX_MODEL_ATTEMPTS = 2;

    private final TicketRepository ticketRepository;
    private final TriageAuditRepository auditRepository;
    private final TriageModelClient modelClient;
    private final TriageProperties properties;
    private final ObjectMapper objectMapper;
    private final String systemPrompt;

    public TicketTriageService(
            TicketRepository ticketRepository,
            TriageAuditRepository auditRepository,
            TriageModelClient modelClient,
            TriageProperties properties,
            ObjectMapper objectMapper
    ) {
        this.ticketRepository = ticketRepository;
        this.auditRepository = auditRepository;
        this.modelClient = modelClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.systemPrompt = loadPrompt(properties.promptVersion());
    }

    @Transactional
    public TicketResponse intake(TicketIntakeRequest request) {
        MDC.put("externalTicketId", request.externalTicketId());
        try {
            Optional<TicketEntity> existing = ticketRepository.findByExternalTicketId(request.externalTicketId());
            if (existing.isPresent()) {
                log.info("Idempotent intake hit");
                return TicketResponse.from(existing.get(), true);
            }

            String baseUserMessage = formatUserMessage(request);
            String currentUserMessage = baseUserMessage;
            TriageDecision decision = null;
            boolean fallbackUsed = false;

            for (int attempt = 1; attempt <= MAX_MODEL_ATTEMPTS; attempt++) {
                try {
                    ModelResult result = modelClient.classify(systemPrompt, currentUserMessage);
                    BigDecimal cost = TicketRules.calculateCostUsd(
                            result.promptTokens(),
                            result.completionTokens(),
                            properties.inputCostPer1kUsd(),
                            properties.outputCostPer1kUsd()
                    );

                    TriageDecision parsed = TriageOutputParser.parseAndValidate(result.rawJson(), objectMapper);
                    decision = TicketRules.applySafetyGuardrails(
                            parsed, request.subject(), request.body(), request.vulnerableCustomer()
                    );

                    auditRepository.save(new TriageAuditEntity(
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
                            "Classified as " + decision.category() + "/" + decision.priority()
                                    + " (confidence=" + String.format("%.2f", decision.confidence()) + ")"
                    ));
                    break;
                } catch (InvalidTriageOutputException ex) {
                    log.warn("Invalid LLM output on attempt {}: {}", attempt, ex.getMessage());
                    auditRepository.save(new TriageAuditEntity(
                            request.externalTicketId(),
                            attempt,
                            properties.llmProvider(),
                            properties.promptVersion(),
                            AuditOutcome.INVALID_OUTPUT,
                            false,
                            0L,
                            0,
                            0,
                            BigDecimal.ZERO,
                            ex.getMessage()
                    ));
                    currentUserMessage = baseUserMessage
                            + "\n\nCorrection: Previous output failed schema validation (" + ex.getMessage()
                            + "). Return strictly valid JSON matching the required enum values.";
                } catch (ModelUnavailableException ex) {
                    log.warn("Model unavailable on attempt {}: {}", attempt, ex.getMessage());
                    auditRepository.save(new TriageAuditEntity(
                            request.externalTicketId(),
                            attempt,
                            properties.llmProvider(),
                            properties.promptVersion(),
                            AuditOutcome.MODEL_ERROR,
                            false,
                            0L,
                            0,
                            0,
                            BigDecimal.ZERO,
                            ex.getMessage()
                    ));
                }
            }

            if (decision == null) {
                fallbackUsed = true;
                decision = TicketRules.classifyWithKeywordRules(
                        request.subject(), request.body(), request.vulnerableCustomer()
                );
                auditRepository.save(new TriageAuditEntity(
                        request.externalTicketId(),
                        MAX_MODEL_ATTEMPTS + 1,
                        "keyword-rules-v1",
                        properties.promptVersion(),
                        AuditOutcome.FALLBACK,
                        true,
                        1L,
                        0,
                        0,
                        BigDecimal.ZERO,
                        "Model failed after " + MAX_MODEL_ATTEMPTS + " attempts; applied deterministic keyword rules."
                ));
            }

            TeamQueue queue = TicketRules.routeToQueue(decision, properties.confidenceThreshold(), fallbackUsed);
            TicketStatus status = TicketRules.resolveStatus(queue);

            TicketEntity saved = ticketRepository.save(new TicketEntity(
                    request.externalTicketId(),
                    request.customerEmail(),
                    request.subject(),
                    request.body(),
                    request.vulnerableCustomer(),
                    decision.category(),
                    decision.priority(),
                    decision.sentiment(),
                    queue,
                    status,
                    decision.confidence(),
                    decision.reasoning(),
                    decision.draftReply(),
                    fallbackUsed
            ));

            log.info("Triaged ticket category={} priority={} queue={} status={} fallback={}",
                    saved.getCategory(), saved.getPriority(), saved.getTeamQueue(), saved.getStatus(), fallbackUsed);
            return TicketResponse.from(saved, false);
        } finally {
            MDC.remove("externalTicketId");
        }
    }

    @Transactional(readOnly = true)
    public TicketPageResponse listTickets(TicketStatus status, TeamQueue teamQueue, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        Page<TicketEntity> result = ticketRepository.findFiltered(status, teamQueue, PageRequest.of(safePage, safeSize));
        List<TicketResponse> items = result.getContent().stream()
                .map(e -> TicketResponse.from(e, false))
                .toList();
        return new TicketPageResponse(items, safePage, safeSize, result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    public TicketDetailResponse getTicketDetail(String externalTicketId) {
        TicketEntity entity = ticketRepository.findByExternalTicketId(externalTicketId)
                .orElseThrow(() -> new TicketNotFoundException(externalTicketId));
        List<AuditEntryResponse> auditEntries = auditRepository
                .findByExternalTicketIdOrderByCreatedAtAscIdAsc(externalTicketId)
                .stream()
                .map(AuditEntryResponse::from)
                .toList();
        return TicketDetailResponse.from(entity, auditEntries);
    }

    @Transactional
    public TicketDetailResponse reviewTicket(String externalTicketId, AgentReviewRequest request) {
        MDC.put("externalTicketId", externalTicketId);
        try {
            TicketEntity entity = ticketRepository.findByExternalTicketId(externalTicketId)
                    .orElseThrow(() -> new TicketNotFoundException(externalTicketId));

            boolean overridden = entity.applyReview(
                    request.agentId(),
                    request.action(),
                    request.editedReply(),
                    request.overrideCategory(),
                    request.overridePriority(),
                    request.overrideTeamQueue(),
                    request.reviewNotes()
            );
            TicketEntity saved = ticketRepository.save(entity);

            List<TriageAuditEntity> existingAudit = auditRepository
                    .findByExternalTicketIdOrderByCreatedAtAscIdAsc(externalTicketId);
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
                    ? ", notes=" + request.reviewNotes().trim() : "");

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
                    summary
            ));

            List<AuditEntryResponse> auditEntries = auditRepository
                    .findByExternalTicketIdOrderByCreatedAtAscIdAsc(externalTicketId)
                    .stream()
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

    private static String loadPrompt(String promptVersion) {
        ClassPathResource resource = new ClassPathResource("prompts/" + promptVersion + ".txt");
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not load prompt resource: prompts/" + promptVersion + ".txt", ex);
        }
    }
}
