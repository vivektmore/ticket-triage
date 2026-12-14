package com.swanvik.tickettriage.web;

import com.swanvik.tickettriage.domain.TeamQueue;
import com.swanvik.tickettriage.domain.TicketStatus;
import com.swanvik.tickettriage.service.TicketTriageService;
import com.swanvik.tickettriage.web.dto.AgentReviewRequest;
import com.swanvik.tickettriage.web.dto.TicketDetailResponse;
import com.swanvik.tickettriage.web.dto.TicketIntakeRequest;
import com.swanvik.tickettriage.web.dto.TicketPageResponse;
import com.swanvik.tickettriage.web.dto.TicketResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Ticket Triage", description = "Support ticket intake, agent queue, and review workflows")
public class TicketController {

    private final TicketTriageService triageService;

    public TicketController(TicketTriageService triageService) {
        this.triageService = triageService;
    }

    @GetMapping("/health")
    @Operation(summary = "Service liveness check (public)")
    public Map<String, String> health() {
        return Map.of("status", "UP", "service", "ticket-triage");
    }

    @PostMapping("/api/v1/tickets")
    @Operation(summary = "Idempotent ticket intake and LLM classification (requires INTAKE_API_KEY)")
    public ResponseEntity<TicketResponse> intake(@Valid @RequestBody TicketIntakeRequest request) {
        TicketResponse response = triageService.intake(request);
        HttpStatus status = response.duplicateIntake() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(response);
    }

    @GetMapping("/api/v1/tickets")
    @Operation(summary = "List tickets ordered by priority then newest (requires AGENT_API_KEY)")
    public TicketPageResponse listTickets(
            @RequestParam(required = false) TicketStatus status,
            @RequestParam(required = false) TeamQueue teamQueue,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        return triageService.listTickets(status, teamQueue, page, size);
    }

    @GetMapping("/api/v1/tickets/{externalTicketId}")
    @Operation(summary = "Get ticket details and append-only audit trail (requires AGENT_API_KEY)")
    public TicketDetailResponse getTicket(@PathVariable String externalTicketId) {
        return triageService.getTicketDetail(externalTicketId);
    }

    @PostMapping("/api/v1/tickets/{externalTicketId}/review")
    @Operation(summary = "Approve, reject, edit reply, or override classification (requires AGENT_API_KEY)")
    public TicketDetailResponse reviewTicket(
            @PathVariable String externalTicketId,
            @Valid @RequestBody AgentReviewRequest request
    ) {
        return triageService.reviewTicket(externalTicketId, request);
    }
}
