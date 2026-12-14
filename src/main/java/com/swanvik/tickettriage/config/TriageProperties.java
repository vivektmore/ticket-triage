package com.swanvik.tickettriage.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.Set;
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

        @Min(0) @Max(10000)
        long retryBackoffMs,

        @Min(1000) @Max(120000)
        long totalBudgetMs,

        @Min(64) @Max(4096)
        int maxOutputTokens,

        @DecimalMin("0.0")
        double inputCostPer1kUsd,

        @DecimalMin("0.0")
        double outputCostPer1kUsd,

        @NotBlank(message = "INTAKE_API_KEY must be set")
        String intakeApiKey,

        @NotBlank(message = "AGENT_API_KEY must be set")
        String agentApiKey,

        @Min(1) @Max(10000)
        int intakeRateLimitPerMinute
) {
    /** The sample keys from .env.example; fine on a laptop, never on a real model provider. */
    static final Set<String> SAMPLE_KEYS = Set.of("local-intake-key", "local-agent-key");

    public TriageProperties {
        if (llmProvider != null && !"fake".equalsIgnoreCase(llmProvider)
                && (isSampleKey(intakeApiKey) || isSampleKey(agentApiKey))) {
            throw new IllegalArgumentException(
                    "INTAKE_API_KEY and AGENT_API_KEY still hold the sample values from .env.example; "
                            + "set real keys before using TRIAGE_LLM_PROVIDER=" + llmProvider);
        }
        if (totalBudgetMs < modelTimeoutMs) {
            throw new IllegalArgumentException(
                    "TRIAGE_TOTAL_BUDGET_MS (" + totalBudgetMs + ") must be at least TRIAGE_MODEL_TIMEOUT_MS ("
                            + modelTimeoutMs + ")");
        }
    }

    private static boolean isSampleKey(String key) {
        return key != null && SAMPLE_KEYS.contains(key);
    }

    @Override
    public String toString() {
        return "TriageProperties[llmProvider=" + llmProvider
                + ", promptVersion=" + promptVersion
                + ", confidenceThreshold=" + confidenceThreshold
                + ", modelTimeoutMs=" + modelTimeoutMs
                + ", retryBackoffMs=" + retryBackoffMs
                + ", totalBudgetMs=" + totalBudgetMs
                + ", maxOutputTokens=" + maxOutputTokens
                + ", intakeRateLimitPerMinute=" + intakeRateLimitPerMinute
                + ", intakeApiKey=***, agentApiKey=***]";
    }
}
