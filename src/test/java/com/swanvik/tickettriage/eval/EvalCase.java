package com.swanvik.tickettriage.eval;

import com.swanvik.tickettriage.domain.TicketCategory;
import com.swanvik.tickettriage.domain.TicketPriority;

public record EvalCase(
        String externalTicketId,
        String customerEmail,
        String subject,
        String body,
        boolean vulnerableCustomer,
        TicketCategory expectedCategory,
        TicketPriority expectedPriority
) {
}
