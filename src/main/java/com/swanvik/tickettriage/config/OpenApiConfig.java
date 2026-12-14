package com.swanvik.tickettriage.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    public static final String API_KEY_SCHEME = "ApiKeyAuth";

    @Bean
    public OpenAPI ticketTriageOpenApi() {
        return new OpenAPI()
                .info(
                        new Info()
                                .title("Swanvik Broadband — Ticket Triage API")
                                .version("0.1.0")
                                .description(
                                        "Support ticket classification, prioritization, routing, and agent review API. "
                                                + "Use INTAKE_API_KEY for POST /api/v1/tickets and AGENT_API_KEY for queue/review endpoints."))
                .addSecurityItem(new SecurityRequirement().addList(API_KEY_SCHEME))
                .components(new Components()
                        .addSecuritySchemes(
                                API_KEY_SCHEME,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.HEADER)
                                        .name("X-API-Key")));
    }
}
