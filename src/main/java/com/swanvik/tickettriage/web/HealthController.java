package com.swanvik.tickettriage.web;

import com.swanvik.tickettriage.config.TriageProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Health", description = "Checks for deployments and monitoring")
public class HealthController {

    private static final Logger log = LoggerFactory.getLogger(HealthController.class);
    private static final int DATABASE_TIMEOUT_SECONDS = 2;

    private final DataSource dataSource;
    private final TriageProperties properties;

    public HealthController(DataSource dataSource, TriageProperties properties) {
        this.dataSource = dataSource;
        this.properties = properties;
    }

    @GetMapping("/health")
    @Operation(summary = "Readiness: the app is up and its database answers (public)")
    public ResponseEntity<Map<String, String>> health() {
        return databaseAnswers()
                ? ResponseEntity.ok(Map.of(
                        "status", "UP",
                        "service", "tickettriage-springai",
                        "automation", properties.automationPaused() ? "paused" : "on"))
                : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body("DOWN"));
    }

    /**
     * Leaves the database out: Azure restarts the app when this fails, which would cut off work in progress without
     * bringing the database back.
     */
    @GetMapping("/live")
    @Operation(summary = "Liveness: the process responds (public)")
    public Map<String, String> live() {
        return body("UP");
    }

    private boolean databaseAnswers() {
        try (Connection connection = dataSource.getConnection()) {
            return connection.isValid(DATABASE_TIMEOUT_SECONDS);
        } catch (SQLException ex) {
            log.error(
                    "Health check: the database did not answer: {}",
                    ex.getClass().getSimpleName());
            return false;
        }
    }

    private static Map<String, String> body(String status) {
        return Map.of("status", status, "service", "tickettriage-springai");
    }
}
