package com.swanvik.tickettriage.config;

import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Stops the app from starting with APP_ENV=production while any key or password still holds a
 * value published in .env.example, whatever model provider is configured.
 */
@Component
public class ProductionSecretsGuard implements InitializingBean {

    /** The sample database password from .env.example. */
    static final String LOCAL_DB_PASSWORD = "local-dev-change-me";

    private final TriageProperties properties;
    private final Environment environment;

    public ProductionSecretsGuard(TriageProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        check(
                environment.getProperty("app.env", "local"),
                properties,
                environment.getProperty("spring.datasource.password", ""));
    }

    static void check(String appEnv, TriageProperties properties, String dbPassword) {
        if (!"production".equalsIgnoreCase(appEnv)) {
            return;
        }
        List<String> problems = new ArrayList<>();
        if (TriageProperties.SAMPLE_KEYS.contains(properties.intakeApiKey())) {
            problems.add("INTAKE_API_KEY still holds the value from .env.example");
        }
        if (TriageProperties.SAMPLE_KEYS.contains(properties.agentApiKey())) {
            problems.add("AGENT_API_KEY still holds the value from .env.example");
        }
        if (dbPassword == null || dbPassword.isBlank() || LOCAL_DB_PASSWORD.equals(dbPassword)) {
            problems.add("DB_PASSWORD must be set to a non-sample value");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("APP_ENV=production: " + String.join("; ", problems));
        }
    }
}
