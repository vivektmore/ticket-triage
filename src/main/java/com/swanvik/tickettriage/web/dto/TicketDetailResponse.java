package com.swanvik.tickettriage.web.dto;

import com.swanvik.tickettriage.persistence.TicketEntity;
import java.util.List;

public record TicketDetailResponse(
        TicketResponse ticket,
        String body,
        List<AuditEntryResponse> auditLog
) {
    public static TicketDetailResponse from(TicketEntity e, List<AuditEntryResponse> auditLog) {
        return new TicketDetailResponse(TicketResponse.from(e, false), e.getBody(), auditLog);
    }
}
