package com.swanvik.tickettriage.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swanvik.tickettriage.config.TriageProperties;
import com.swanvik.tickettriage.domain.AuditOutcome;
import com.swanvik.tickettriage.domain.CustomerSentiment;
import com.swanvik.tickettriage.domain.ReviewAction;
import com.swanvik.tickettriage.domain.TeamQueue;
import com.swanvik.tickettriage.domain.TicketCategory;
import com.swanvik.tickettriage.domain.TicketPriority;
import com.swanvik.tickettriage.domain.TicketStatus;
import com.swanvik.tickettriage.domain.TriageException.ModelUnavailableException;
import com.swanvik.tickettriage.domain.TriageException.TicketNotFoundException;
import com.swanvik.tickettriage.model.ModelResult;
import com.swanvik.tickettriage.model.TriageModelClient;
import com.swanvik.tickettriage.persistence.TicketEntity;
import com.swanvik.tickettriage.persistence.TicketRepository;
import com.swanvik.tickettriage.persistence.TriageAuditEntity;
import com.swanvik.tickettriage.persistence.TriageAuditRepository;
import com.swanvik.tickettriage.web.dto.AgentReviewRequest;
import com.swanvik.tickettriage.web.dto.TicketDetailResponse;
import com.swanvik.tickettriage.web.dto.TicketIntakeRequest;
import com.swanvik.tickettriage.web.dto.TicketResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionOperations;

class TicketTriageServiceTest {

    private TicketRepository ticketRepository;
    private TriageAuditRepository auditRepository;
    private TriageModelClient modelClient;
    private TicketTriageService service;
    private final MutableClock clock = new MutableClock();
    private final List<Long> sleeps = new ArrayList<>();

    /** A clock the tests move forward by hand, to simulate slow model calls. */
    private static final class MutableClock extends Clock {
        private long millis = 1_000_000L;

        void advance(long ms) {
            millis += ms;
        }

        @Override
        public long millis() {
            return millis;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @BeforeEach
    void setUp() {
        ticketRepository = mock(TicketRepository.class);
        auditRepository = mock(TriageAuditRepository.class);
        modelClient = mock(TriageModelClient.class);

        when(ticketRepository.findByExternalTicketId(anyString())).thenReturn(Optional.empty());
        when(ticketRepository.save(any(TicketEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(ticketRepository.saveAndFlush(any(TicketEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        service = serviceWith(props(5000, 0, 12000));
    }

    private static TriageProperties props(long timeoutMs, long backoffMs, long budgetMs) {
        return new TriageProperties(
                "fake",
                "triage-v1",
                0.70,
                timeoutMs,
                backoffMs,
                budgetMs,
                512,
                0.00015,
                0.00060,
                "intake-key",
                "agent-key",
                60);
    }

    private TicketTriageService serviceWith(TriageProperties props) {
        return new TicketTriageService(
                ticketRepository,
                auditRepository,
                modelClient,
                props,
                new ObjectMapper(),
                TransactionOperations.withoutTransaction(),
                clock,
                sleeps::add);
    }

    @SuppressWarnings("unchecked")
    private List<TriageAuditEntity> savedAuditRows() {
        ArgumentCaptor<Iterable<TriageAuditEntity>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(auditRepository).saveAll(captor.capture());
        List<TriageAuditEntity> rows = new ArrayList<>();
        captor.getValue().forEach(rows::add);
        return rows;
    }

    @Test
    void retriesOnceWithCorrectionHintOnInvalidJsonThenSucceeds() {
        String validJson =
                "{\"category\":\"BILLING\",\"priority\":\"P3\",\"sentiment\":\"FRUSTRATED\",\"confidence\":0.91,\"reasoning\":\"Duplicate charge\",\"draftReply\":\"We are checking your invoice.\"}";
        when(modelClient.classify(anyString(), anyString()))
                .thenReturn(new ModelResult("not valid json", "test-model", 100, 20, 40L))
                .thenReturn(new ModelResult(validJson, "test-model", 110, 45, 55L));

        TicketResponse response = service.intake(new TicketIntakeRequest(
                "TKT-RETRY-1", "alex.doe@example.com", "Charged twice", "Duplicate bill this month.", false));

        assertThat(response.fallbackUsed()).isFalse();
        assertThat(response.category()).isEqualTo(TicketCategory.BILLING);
        assertThat(response.teamQueue()).isEqualTo(TeamQueue.BILLING_DESK);

        ArgumentCaptor<String> userMsgCaptor = ArgumentCaptor.forClass(String.class);
        verify(modelClient, times(2)).classify(anyString(), userMsgCaptor.capture());
        assertThat(userMsgCaptor.getAllValues().get(1)).contains("Correction:");
        assertThat(savedAuditRows())
                .extracting(TriageAuditEntity::getOutcome)
                .containsExactly(AuditOutcome.INVALID_OUTPUT, AuditOutcome.SUCCESS);
    }

    @Test
    void fallsBackToKeywordRulesWhenModelThrowsTwice() {
        when(modelClient.classify(anyString(), anyString()))
                .thenThrow(new ModelUnavailableException("timeout", new RuntimeException("timeout")));

        TicketResponse response = service.intake(new TicketIntakeRequest(
                "TKT-FALLBACK-1", "claire.doe@example.com", "No internet", "Router red light and offline.", true));

        assertThat(response.fallbackUsed()).isTrue();
        assertThat(response.category()).isEqualTo(TicketCategory.OUTAGE);
        assertThat(response.priority()).isEqualTo(TicketPriority.P1);
        assertThat(response.teamQueue()).isEqualTo(TeamQueue.NETWORK_OPS);
        verify(modelClient, times(2)).classify(anyString(), anyString());
        assertThat(savedAuditRows())
                .extracting(TriageAuditEntity::getOutcome)
                .containsExactly(AuditOutcome.MODEL_ERROR, AuditOutcome.MODEL_ERROR, AuditOutcome.FALLBACK);
    }

    @Test
    void waitsForTheBackoffBeforeRetrying() {
        service = serviceWith(props(5000, 750, 12000));
        when(modelClient.classify(anyString(), anyString()))
                .thenThrow(new ModelUnavailableException("503", new RuntimeException("503")));

        service.intake(new TicketIntakeRequest(
                "TKT-BACKOFF-1", "ana.diaz@example.com", "Bill question", "Why is my invoice higher?", false));

        assertThat(sleeps).containsExactly(750L);
        verify(modelClient, times(2)).classify(anyString(), anyString());
    }

    @Test
    void skipsRetryWhenAnotherFullTimeoutWouldBreakTheTimeBudget() {
        service = serviceWith(props(5000, 500, 8000));
        when(modelClient.classify(anyString(), anyString())).thenAnswer(inv -> {
            clock.advance(5000);
            throw new ModelUnavailableException("timed out", new RuntimeException("timeout"));
        });

        TicketResponse response = service.intake(new TicketIntakeRequest(
                "TKT-BUDGET-1", "lee.wong@example.com", "No internet", "Everything is offline.", false));

        assertThat(response.fallbackUsed()).isTrue();
        verify(modelClient, times(1)).classify(anyString(), anyString());
        assertThat(sleeps).isEmpty();
        assertThat(savedAuditRows())
                .extracting(TriageAuditEntity::getOutcome)
                .containsExactly(AuditOutcome.MODEL_ERROR, AuditOutcome.FALLBACK);
    }

    @Test
    void answersAsDuplicateWhenAConcurrentDeliveryWonTheInsert() {
        String validJson =
                "{\"category\":\"BILLING\",\"priority\":\"P3\",\"sentiment\":\"NEUTRAL\",\"confidence\":0.9,\"reasoning\":\"Bill\",\"draftReply\":\"Checking.\"}";
        when(modelClient.classify(anyString(), anyString()))
                .thenReturn(new ModelResult(validJson, "test-model", 100, 20, 40L));
        TicketEntity stored = new TicketEntity(
                "TKT-RACE-1",
                "ivy.park@example.com",
                "Bill",
                "Invoice question",
                false,
                TicketCategory.BILLING,
                TicketPriority.P3,
                CustomerSentiment.NEUTRAL,
                TeamQueue.BILLING_DESK,
                TicketStatus.TRIAGED,
                0.9,
                "Bill",
                "Checking.",
                false);
        when(ticketRepository.findByExternalTicketId("TKT-RACE-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(stored));
        when(ticketRepository.saveAndFlush(any(TicketEntity.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        TicketResponse response = service.intake(
                new TicketIntakeRequest("TKT-RACE-1", "ivy.park@example.com", "Bill", "Invoice question", false));

        assertThat(response.duplicateIntake()).isTrue();
    }

    @Test
    void refusesSampleKeysWhenARealModelProviderIsConfigured() {
        assertThatThrownBy(() -> new TriageProperties(
                        "azure-openai",
                        "triage-v1",
                        0.70,
                        5000,
                        0,
                        12000,
                        512,
                        0.00015,
                        0.00060,
                        "local-intake-key",
                        "a-real-agent-key",
                        60))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sample values");
    }

    @Test
    void rejectsATotalBudgetShorterThanOneModelTimeout() {
        assertThatThrownBy(() -> props(5000, 0, 4000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TRIAGE_TOTAL_BUDGET_MS");
    }

    @Test
    void routesLowConfidenceToNeedsHuman() {
        String lowConf =
                "{\"category\":\"BILLING\",\"priority\":\"P3\",\"sentiment\":\"NEUTRAL\",\"confidence\":0.52,\"reasoning\":\"Ambiguous\",\"draftReply\":\"Thanks for reaching out.\"}";
        when(modelClient.classify(anyString(), anyString()))
                .thenReturn(new ModelResult(lowConf, "test-model", 90, 30, 30L));

        TicketResponse response = service.intake(new TicketIntakeRequest(
                "TKT-LOWCONF-1", "sam.lee@example.com", "Account question", "Not sure about my plan.", false));

        assertThat(response.teamQueue()).isEqualTo(TeamQueue.NEEDS_HUMAN);
        assertThat(response.status()).isEqualTo(TicketStatus.NEEDS_HUMAN);
    }

    @Test
    void agentOverrideUpdatesClassificationAndLogsAuditEntry() {
        TicketEntity entity = new TicketEntity(
                "TKT-REV-1",
                "nora@example.com",
                "Line question",
                "Unclear note",
                false,
                TicketCategory.OTHER,
                TicketPriority.P4,
                CustomerSentiment.NEUTRAL,
                TeamQueue.NEEDS_HUMAN,
                TicketStatus.NEEDS_HUMAN,
                0.45,
                "Ambiguous",
                "Initial draft",
                false);
        List<TriageAuditEntity> storedAudits = new ArrayList<>();
        when(ticketRepository.findByExternalTicketId("TKT-REV-1")).thenReturn(Optional.of(entity));
        when(auditRepository.save(any(TriageAuditEntity.class))).thenAnswer(inv -> {
            TriageAuditEntity a = inv.getArgument(0);
            storedAudits.add(a);
            return a;
        });
        when(auditRepository.findByExternalTicketIdOrderByCreatedAtAscIdAsc("TKT-REV-1"))
                .thenAnswer(inv -> List.copyOf(storedAudits));

        TicketDetailResponse detail = service.reviewTicket(
                "TKT-REV-1",
                new AgentReviewRequest(
                        "agent-07",
                        ReviewAction.APPROVE,
                        "Updated helpful reply.",
                        TicketCategory.BILLING,
                        TicketPriority.P2,
                        null,
                        "Customer actually had suspended billing."));

        assertThat(detail.ticket().status()).isEqualTo(TicketStatus.APPROVED);
        assertThat(detail.ticket().category()).isEqualTo(TicketCategory.BILLING);
        assertThat(detail.ticket().priority()).isEqualTo(TicketPriority.P2);
        assertThat(detail.ticket().teamQueue()).isEqualTo(TeamQueue.BILLING_DESK);
        assertThat(detail.ticket().draftReply()).isEqualTo("Updated helpful reply.");
        assertThat(detail.auditLog()).hasSize(1);
        assertThat(detail.auditLog().get(0).outcome()).isEqualTo(AuditOutcome.AGENT_OVERRIDDEN);
        assertThat(detail.auditLog().get(0).actor()).isEqualTo("agent:agent-07");
    }

    @Test
    void throwsNotFoundForMissingTicket() {
        assertThatThrownBy(() -> service.getTicketDetail("DOES-NOT-EXIST")).isInstanceOf(TicketNotFoundException.class);
    }

    @Test
    void rejectsReviewAndExplicitQueueOverrideLogsExpectedOutcomes() {
        TicketEntity entity = new TicketEntity(
                "TKT-REJ-1",
                "nora@example.com",
                "Billing question",
                "Check charge",
                false,
                TicketCategory.BILLING,
                TicketPriority.P3,
                CustomerSentiment.NEUTRAL,
                TeamQueue.BILLING_DESK,
                TicketStatus.TRIAGED,
                0.88,
                "Billing",
                "Original draft",
                false);
        List<TriageAuditEntity> storedAudits = new ArrayList<>();
        when(ticketRepository.findByExternalTicketId("TKT-REJ-1")).thenReturn(Optional.of(entity));
        when(auditRepository.save(any(TriageAuditEntity.class))).thenAnswer(inv -> {
            TriageAuditEntity a = inv.getArgument(0);
            storedAudits.add(a);
            return a;
        });
        when(auditRepository.findByExternalTicketIdOrderByCreatedAtAscIdAsc("TKT-REJ-1"))
                .thenAnswer(inv -> List.copyOf(storedAudits));

        TicketDetailResponse rejected = service.reviewTicket(
                "TKT-REJ-1", new AgentReviewRequest("agent-09", ReviewAction.REJECT, "   ", null, null, null, null));
        assertThat(rejected.ticket().status()).isEqualTo(TicketStatus.REJECTED);
        assertThat(rejected.ticket().draftReply()).isEqualTo("Original draft");
        assertThat(rejected.auditLog().get(0).outcome()).isEqualTo(AuditOutcome.AGENT_REJECTED);

        TicketDetailResponse overriddenQueue = service.reviewTicket(
                "TKT-REJ-1",
                new AgentReviewRequest(
                        "agent-09",
                        ReviewAction.APPROVE,
                        null,
                        TicketCategory.BILLING,
                        TicketPriority.P3,
                        TeamQueue.RETENTION,
                        "   "));
        assertThat(overriddenQueue.ticket().status()).isEqualTo(TicketStatus.APPROVED);
        assertThat(overriddenQueue.ticket().teamQueue()).isEqualTo(TeamQueue.RETENTION);
        assertThat(overriddenQueue.auditLog().get(1).outcome()).isEqualTo(AuditOutcome.AGENT_OVERRIDDEN);
    }
}
