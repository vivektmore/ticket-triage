package com.swanvik.tickettriage.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ProductionSecretsGuardTest {

    private static TriageProperties props(String intakeKey, String agentKey) {
        return new TriageProperties(
                "fake", "triage-v1", 0.70, 5000, 0, 12000, 512, 0.00015, 0.00060, intakeKey, agentKey, 2, false);
    }

    @Test
    void localRunsAcceptTheSampleValues() {
        assertThatCode(() -> ProductionSecretsGuard.check(
                        "local", props("local-intake-key", "local-agent-key"), "local-dev-change-me"))
                .doesNotThrowAnyException();
    }

    @Test
    void productionRefusesSampleKeysEvenWithTheFakeProvider() {
        assertThatThrownBy(() -> ProductionSecretsGuard.check(
                        "production", props("local-intake-key", "real-agent-key"), "real-db-password"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("INTAKE_API_KEY");
    }

    @Test
    void productionRefusesTheSampleOrEmptyDatabasePassword() {
        assertThatThrownBy(() -> ProductionSecretsGuard.check(
                        "production", props("real-intake-key", "real-agent-key"), "local-dev-change-me"))
                .hasMessageContaining("DB_PASSWORD");
        assertThatThrownBy(() ->
                        ProductionSecretsGuard.check("production", props("real-intake-key", "real-agent-key"), ""))
                .hasMessageContaining("DB_PASSWORD");
    }

    @Test
    void productionStartsWithRealValues() {
        assertThatCode(() -> ProductionSecretsGuard.check(
                        "production", props("real-intake-key", "real-agent-key"), "real-db-password"))
                .doesNotThrowAnyException();
    }
}
