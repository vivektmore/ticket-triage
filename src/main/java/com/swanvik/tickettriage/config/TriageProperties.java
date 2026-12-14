package com.swanvik.tickettriage.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "triage")
public record TriageProperties(
        @NotBlank
        @Pattern(regexp = "azure-openai|ollama|fake", message = "triage.llm-provider must be azure-openai, ollama, or fake")
        String llmProvider,

        @NotBlank
        String promptVersion,

        @DecimalMin("0.0") @DecimalMax("1.0")
        double confidenceThreshold,

        @Min(500) @Max(60000)
        long modelTimeoutMs,

        @Min(64) @Max(4096)
        int maxOutputTokens,

        @DecimalMin("0.0")
        double inputCostPer1kUsd,

        @DecimalMin("0.0")
        double outputCostPer1kUsd,

        @NotBlank
        String intakeApiKey,

        @NotBlank
        String agentApiKey,

        @Min(1) @Max(10000)
        int intakeRateLimitPerMinute
) {
    @Override
    public String toString() {
        return "TriageProperties[llmProvider=" + llmProvider
                + ", promptVersion=" + promptVersion
                + ", confidenceThreshold=" + confidenceThreshold
                + ", modelTimeoutMs=" + modelTimeoutMs
                + ", maxOutputTokens=" + maxOutputTokens
                + ", intakeRateLimitPerMinute=" + intakeRateLimitPerMinute
                + ", intakeApiKey=***, agentApiKey=***]";
    }
}
