package com.swanvik.tickettriage.web.dto;

import com.swanvik.tickettriage.domain.ReviewAction;
import com.swanvik.tickettriage.domain.TeamQueue;
import com.swanvik.tickettriage.domain.TicketCategory;
import com.swanvik.tickettriage.domain.TicketPriority;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AgentReviewRequest(
        @NotBlank @Size(max = 128) String agentId,
        @NotNull ReviewAction action,
        @Size(max = 2000) String editedReply,
        TicketCategory overrideCategory,
        TicketPriority overridePriority,
        TeamQueue overrideTeamQueue,
        @Size(max = 500) String reviewNotes
) {
}
