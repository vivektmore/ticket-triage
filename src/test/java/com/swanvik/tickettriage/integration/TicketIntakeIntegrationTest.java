package com.swanvik.tickettriage.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.swanvik.tickettriage.persistence.TriageAuditRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(
        properties = {
            "triage.llm-provider=fake",
            "spring.ai.model.chat=none",
            "triage.intake-api-key=test-intake-key",
            "triage.agent-api-key=test-agent-key",
            "triage.intake-rate-limit-per-minute=100"
        })
class TicketIntakeIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16.6-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TriageAuditRepository auditRepository;

    @Test
    void endToEndLifecycleIdempotencyQueueReviewAndAudit() throws Exception {
        String outagePayload = """
                {
                  "externalTicketId": "SWV-INT-1001",
                  "customerEmail": "claire.bennett@example.com",
                  "subject": "No internet since 7am",
                  "body": "Router has a red light and my medical alert device is offline.",
                  "vulnerableCustomer": true
                }
                """;

        // 1. First intake -> 201 Created, P1 OUTAGE -> NETWORK_OPS
        mockMvc.perform(post("/api/v1/tickets")
                        .header("X-API-Key", "test-intake-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(outagePayload))
                .andExpect(status().isCreated())
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.category").value("OUTAGE"))
                .andExpect(jsonPath("$.priority").value("P1"))
                .andExpect(jsonPath("$.teamQueue").value("NETWORK_OPS"))
                .andExpect(jsonPath("$.duplicateIntake").value(false));

        // 2. Duplicate intake -> 200 OK, duplicateIntake=true, no extra audit rows
        mockMvc.perform(post("/api/v1/tickets")
                        .header("X-API-Key", "test-intake-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(outagePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicateIntake").value(true));

        assertThat(auditRepository.findByExternalTicketIdOrderByCreatedAtAscIdAsc("SWV-INT-1001"))
                .hasSize(1);

        // 3. List queue with AGENT_API_KEY
        mockMvc.perform(get("/api/v1/tickets")
                        .header("X-API-Key", "test-agent-key")
                        .param("status", "TRIAGED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].externalTicketId").value("SWV-INT-1001"));

        // 4. Agent reviews & approves draft reply
        String reviewPayload = """
                {
                  "agentId": "agent-42",
                  "action": "APPROVE",
                  "editedReply": "Hi Claire, Network Ops has escalated your line to P1.",
                  "reviewNotes": "Verified vulnerable customer flag."
                }
                """;
        mockMvc.perform(post("/api/v1/tickets/SWV-INT-1001/review")
                        .header("X-API-Key", "test-agent-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket.status").value("APPROVED"))
                .andExpect(jsonPath("$.ticket.reviewedBy").value("agent-42"))
                .andExpect(jsonPath("$.auditLog.length()").value(2))
                .andExpect(jsonPath("$.auditLog[1].outcome").value("AGENT_APPROVED"));

        // 5. Public endpoints (/health, /live and OpenAPI docs) work without key
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/live")).andExpect(status().isOk());
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }

    @Test
    void intakeWithoutVulnerableFlagDefaultsToFalse() throws Exception {
        String payload = """
                {
                  "externalTicketId": "SWV-INT-1002",
                  "customerEmail": "omar.reyes@example.com",
                  "subject": "Question about my bill",
                  "body": "Why did my invoice go up this month?"
                }
                """;
        mockMvc.perform(post("/api/v1/tickets")
                        .header("X-API-Key", "test-intake-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.vulnerableCustomer").value(false));
    }

    @Test
    void enforcesAuthScopeValidationAndNotFound() throws Exception {
        // Missing key -> 401
        mockMvc.perform(get("/api/v1/tickets"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.title").value("Missing API Key"));

        // Wrong scope -> 403
        mockMvc.perform(get("/api/v1/tickets").header("X-API-Key", "test-intake-key"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.title").value("Insufficient Scope"));

        // Invalid payload -> 400
        String badPayload =
                "{\"externalTicketId\":\"\",\"customerEmail\":\"bad-email\",\"subject\":\"\",\"body\":\"\"}";
        mockMvc.perform(post("/api/v1/tickets")
                        .header("X-API-Key", "test-intake-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Validation Error"));

        // Malformed JSON -> 400 Bad Request + preserved X-Request-Id header
        mockMvc.perform(post("/api/v1/tickets")
                        .header("X-API-Key", "test-intake-key")
                        .header("X-Request-Id", "req-custom-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("X-Request-Id", "req-custom-123"))
                .andExpect(jsonPath("$.title").value("Bad Request"));

        // Missing ticket -> 404
        mockMvc.perform(get("/api/v1/tickets/UNKNOWN-999").header("X-API-Key", "test-agent-key"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Ticket Not Found"));
    }
}
