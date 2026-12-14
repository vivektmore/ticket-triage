package com.swanvik.tickettriage.web.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TicketIntakeRequest(
        @NotBlank @Size(max = 128) String externalTicketId,
        @NotBlank @Email @Size(max = 255) String customerEmail,
        @NotBlank @Size(max = 255) String subject,
        @NotBlank @Size(max = 4000) String body,
        boolean vulnerableCustomer
) {
}
