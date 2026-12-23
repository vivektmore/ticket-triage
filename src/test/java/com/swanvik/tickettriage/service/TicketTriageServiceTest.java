package com.swanvik.tickettriage.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.ObjectMapper;

class TicketTriageServiceTest {

    private TicketRepository ticketRepository;
    private TriageAuditRepository auditRepository;
    private TriageModelClient modelClient;
    private TicketTriageService service;
    private final List<Long> sleeps = new ArrayList<>();
    /** Monotonic milliseconds the tests move forward by hand, to simulate slow model calls. */
    private long nowMillis = 1_000_000L;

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
                60,
                false);
    }

    private TicketTriageService serviceWith(TriageProperties props) {
        return serviceWith(props, TransactionOperations.withoutTransaction());
    }

    private TicketTriageService serviceWith(TriageProperties props, TransactionOperations transactions) {
        return new TicketTriageService(
                ticketRepository,
                auditRepository,
                modelClient,
                props,
                new ObjectMapper(),
                transactions,
                () -> nowMillis,
                sleeps::add);
    }

    private List<TriageAuditEntity> savedAuditRows() {
        return savedAuditBatches(1).get(0);
    }

    @SuppressWarnings("unchecked")
    private List<List<TriageAuditEntity>> savedAuditBatches(int expectedCalls) {
        ArgumentCaptor<Iterable<TriageAuditEntity>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(auditRepository, times(expectedCalls)).saveAll(captor.capture());
        List<List<TriageAuditEntity>> batches = new ArrayList<>();
        for (Iterable<TriageAuditEntity> batch : captor.getAllValues()) {
            List<TriageAuditEntity> rows = new ArrayList<>();
            batch.forEach(rows::add);
            batches.add(rows);
        }
        return batches;
    }

    /** Behaves like a pooled connection: refuses to start a transaction on an interrupted thread. */
    private static final class InterruptSensitiveTransactions implements TransactionOperations {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IllegalStateException("Interrupted during connection acquisition");
            }
            return action.doInTransaction(new SimpleTransactionStatus());
        }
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

    /** The failure alert in infra/main.tf searches the log for this text. */
    @Test
    void aFallbackLogsTheTextTheFailureAlertLooksFor() throws IOException {
        when(modelClient.classify(anyString(), anyString()))
                .thenThrow(new ModelUnavailableException("timeout", new RuntimeException("timeout")));
        Logger logger = (Logger) LoggerFactory.getLogger(TicketTriageService.class);
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        logger.addAppender(lines);
        try {
            service.intake(new TicketIntakeRequest(
                    "TKT-ALERT-1", "claire.doe@example.com", "No internet", "Router red light and offline.", false));
        } finally {
            logger.detachAppender(lines);
        }

        assertThat(lines.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(m -> m.contains("fallback=true"));
        assertThat(Files.readString(Path.of("infra/main.tf"))).contains("fallback=true");
    }

    @Test
    void killSwitchTriagesWithKeywordRulesWithoutCallingTheModel() {
        TriageProperties base = props(5000, 0, 12000);
        service = serviceWith(new TriageProperties(
                base.llmProvider(),
                base.promptVersion(),
                base.confidenceThreshold(),
                base.modelTimeoutMs(),
                base.retryBackoffMs(),
                base.totalBudgetMs(),
                base.maxOutputTokens(),
                base.inputCostPer1kUsd(),
                base.outputCostPer1kUsd(),
                base.intakeApiKey(),
                base.agentApiKey(),
                base.intakeRateLimitPerMinute(),
                true));

        TicketResponse response = service.intake(new TicketIntakeRequest(
                "TKT-PAUSED-1", "sam.lee@example.com", "No internet", "Router red light and offline.", false));

        assertThat(response.fallbackUsed()).isTrue();
        assertThat(response.category()).isEqualTo(TicketCategory.OUTAGE);
        verify(modelClient, never()).classify(anyString(), anyString());
        List<TriageAuditEntity> rows = savedAuditRows();
        assertThat(rows).extracting(TriageAuditEntity::getOutcome).containsExactly(AuditOutcome.FALLBACK);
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
        service = serviceWith(props(5000, 500, 10500));
        when(modelClient.classify(anyString(), anyString())).thenAnswer(inv -> {
            nowMillis += 5600; // the first attempt ran past its own timeout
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
    void retriesOnceAfterATimeoutWithTheDefaultTimings() {
        service = serviceWith(props(15000, 500, 31000));
        String validJson =
                "{\"category\":\"OUTAGE\",\"priority\":\"P2\",\"sentiment\":\"FRUSTRATED\",\"confidence\":0.9,\"reasoning\":\"Offline\",\"draftReply\":\"Checking your line.\"}";
        when(modelClient.classify(anyString(), anyString()))
                .thenAnswer(inv -> {
                    nowMillis += 15000;
                    throw new ModelUnavailableException("timed out", new RuntimeException("timeout"));
                })
                .thenReturn(new ModelResult(validJson, "test-model", 100, 20, 40L));

        TicketResponse response = service.intake(new TicketIntakeRequest(
                "TKT-TIMEOUT-1", "max.ito@example.com", "No internet", "Offline since morning.", false));

        assertThat(response.fallbackUsed()).isFalse();
        assertThat(sleeps).containsExactly(500L);
        verify(modelClient, times(2)).classify(anyString(), anyString());
    }

    @Test
    void rejectsABudgetThatCannotFitARetryAfterATimeout() {
        assertThatThrownBy(() -> props(15000, 500, 20000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TRIAGE_TOTAL_BUDGET_MS");
    }

    @Test
    void keepsTheTicketAndTheInterruptFlagWhenTheRequestThreadIsInterrupted() {
        service = serviceWith(props(5000, 0, 12000), new InterruptSensitiveTransactions());
        when(modelClient.classify(anyString(), anyString())).thenAnswer(inv -> {
            Thread.currentThread().interrupt();
            throw new ModelUnavailableException("interrupted", new InterruptedException());
        });

        try {
            TicketResponse response = service.intake(new TicketIntakeRequest(
                    "TKT-INT-1", "kai.lund@example.com", "No internet", "Router offline.", false));

            assertThat(response.fallbackUsed()).isTrue();
            verify(modelClient, times(1)).classify(anyString(), anyString());
            verify(ticketRepository).saveAndFlush(any(TicketEntity.class));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted(); // don't leak the flag into other tests
        }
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
        // The losing request's model calls were still made and paid for, so they are logged on their own.
        List<List<TriageAuditEntity>> batches = savedAuditBatches(2);
        assertThat(batches.get(1)).extracting(TriageAuditEntity::getOutcome).containsExactly(AuditOutcome.SUCCESS);
        assertThat(batches.get(1).get(0)).isNotSameAs(batches.get(0).get(0));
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
                        60,
                        false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sample values");
    }

    @Test
    void allowsSampleKeysWithLocalOllama() {
        assertThatCode(() -> new TriageProperties(
                        "ollama",
                        "triage-v1",
                        0.70,
                        15000,
                        500,
                        31000,
                        512,
                        0.00015,
                        0.00060,
                        "local-intake-key",
                        "local-agent-key",
                        60,
                        false))
                .doesNotThrowAnyException();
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
