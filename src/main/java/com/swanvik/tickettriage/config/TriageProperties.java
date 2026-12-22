package com.swanvik.tickettriage.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "triage")
public record TriageProperties(
        @NotBlank
        @Pattern(
                regexp = "azure-openai|ollama|fake",
                message = "triage.llm-provider must be azure-openai, ollama, or fake")
        String llmProvider,

        @NotBlank String promptVersion,

        @DecimalMin("0.0") @DecimalMax("1.0") double confidenceThreshold,

        @Min(500) @Max(60000) long modelTimeoutMs,

        @Min(0) @Max(10000) long retryBackoffMs,

        @Min(1000) @Max(130000) long totalBudgetMs,

        @Min(64) @Max(4096) int maxOutputTokens,

        @DecimalMin("0.0") double inputCostPer1kUsd,

        @DecimalMin("0.0") double outputCostPer1kUsd,

        @NotBlank(message = "INTAKE_API_KEY must be set") String intakeApiKey,

        @NotBlank(message = "AGENT_API_KEY must be set") String agentApiKey,

        @Min(1) @Max(10000) int intakeRateLimitPerMinute,

        /** Kill switch: true skips the model and triages with keyword rules only, without a redeploy. */
        boolean automationPaused) {
    /** The sample keys from .env.example; fine on a laptop, never with a hosted model provider. */
    static final Set<String> SAMPLE_KEYS = Set.of("local-intake-key", "local-agent-key");

    /** Providers that only run on the developer's machine, where the sample keys are acceptable. */
    static final Set<String> LOCAL_PROVIDERS = Set.of("fake", "ollama");

    public TriageProperties {
        if (llmProvider != null
                && !LOCAL_PROVIDERS.contains(llmProvider.toLowerCase(Locale.ROOT))
                && (isSampleKey(intakeApiKey) || isSampleKey(agentApiKey))) {
            throw new IllegalArgumentException(
                    "INTAKE_API_KEY and AGENT_API_KEY still hold the sample values from .env.example; "
                            + "set real keys before using TRIAGE_LLM_PROVIDER=" + llmProvider);
        }
        long neededForOneRetry = 2 * modelTimeoutMs + retryBackoffMs;
        if (totalBudgetMs < neededForOneRetry) {
            throw new IllegalArgumentException("TRIAGE_TOTAL_BUDGET_MS (" + totalBudgetMs
                    + ") must be at least twice TRIAGE_MODEL_TIMEOUT_MS plus TRIAGE_RETRY_BACKOFF_MS ("
                    + neededForOneRetry + "), so a timed-out call can be retried once");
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
                + ", automationPaused=" + automationPaused
                + ", intakeApiKey=***, agentApiKey=***]";
    }
}
