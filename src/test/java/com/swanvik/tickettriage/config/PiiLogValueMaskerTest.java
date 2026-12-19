package com.swanvik.tickettriage.config;

import static net.logstash.logback.argument.StructuredArguments.kv;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.OutputStreamAppender;
import ch.qos.logback.core.status.Status;
import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class PiiLogValueMaskerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static String sampleValue(String tag) {
        return String.join("-", "unit", "sample", tag);
    }

    @Test
    void redactTextStripsQueryStringsSecretsAndPii() {
        String bearerVal = sampleValue("alpha");
        String headerVal = sampleValue("beta");
        String queryVal = sampleValue("gamma");
        String headerPair = String.join(": ", "X-Api-Key", headerVal);

        String reqPart = "POST /api/v1/tickets?q=" + queryVal + "&email=jane@example.com";
        String authPart = "Authorization: Bearer " + bearerVal + " " + headerPair;
        String piiPart = "jane.doe@example.com +12125550142 +1 (555) 010-0123 +44 20 7946 0958 555-0199";
        String safePart = "ticket TKT-1042 on 2026-12-19 from 127.0.0.1:8080";
        String raw = String.join(" ", reqPart, authPart, piiPart, safePart);

        String scrubbed = PiiLogValueMasker.redactText(raw);

        assertThat(scrubbed)
                .doesNotContain(bearerVal)
                .doesNotContain(headerVal)
                .doesNotContain(queryVal)
                .doesNotContain("jane@example.com")
                .doesNotContain("jane.doe@example.com")
                .doesNotContain("2125550142")
                .doesNotContain("010-0123")
                .doesNotContain("7946 0958")
                .doesNotContain("555-0199")
                .contains("POST /api/v1/tickets ")
                .contains("TKT-1042")
                .contains("2026-12-19")
                .contains("127.0.0.1:8080");
    }

    @Test
    void maskReturnsNullForUnchangedOrNullValues() {
        PiiLogValueMasker masker = new PiiLogValueMasker();
        assertThat(masker.mask(null, null)).isNull();
        assertThat(masker.mask(null, 42)).isNull();
        assertThat(masker.mask(null, "Ticket TKT-1042 triaged")).isNull();
        assertThat(PiiLogValueMasker.redactText(null)).isNull();
        assertThat(PiiLogValueMasker.redactText("")).isEmpty();
    }

    @Test
    void logbackSpringXmlMasksSensitiveFieldsMessagesAndExceptions() throws Exception {
        LoggerContext context = new LoggerContext();
        try {
            JoranConfigurator configurator = new JoranConfigurator();
            // A fresh context has no MDC adapter in Logback 1.5; share the one MDC.put writes to.
            context.setMDCAdapter(MDC.getMDCAdapter());
            configurator.setContext(context);
            URL configUrl = getClass().getClassLoader().getResource("logback-spring.xml");
            assertThat(configUrl).isNotNull();
            configurator.doConfigure(configUrl);

            assertThat(context.getStatusManager().getCopyOfStatusList()).noneMatch(s -> s.getLevel() == Status.ERROR);

            Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
            Appender<ILoggingEvent> appender = root.getAppender("JSON_CONSOLE");
            assertThat(appender).isInstanceOf(OutputStreamAppender.class);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ((OutputStreamAppender<ILoggingEvent>) appender).setOutputStream(out);

            String bearerVal = sampleValue("delta");
            String apiVal = sampleValue("epsilon");
            MDC.put("requestId", "req-123");
            MDC.put("externalTicketId", "TKT-1042");
            try {
                Logger appLogger = context.getLogger("com.swanvik.tickettriage.service.TicketTriageService");
                RuntimeException cause = new RuntimeException("Upstream failed for bob@example.com phone 555-0142");
                appLogger.error(
                        "Failed intake for {} via /api/v1/tickets?k={} Bearer {}",
                        "jane.doe@example.com",
                        apiVal,
                        bearerVal,
                        kv("customerEmail", "jane.doe@example.com"),
                        kv("reporterName", "Jane Doe"),
                        kv("apiKey", apiVal),
                        cause);
            } finally {
                MDC.clear();
            }

            String jsonLine = out.toString(StandardCharsets.UTF_8).trim();
            JsonNode node = MAPPER.readTree(jsonLine);

            assertThat(node.get("requestId").asString()).isEqualTo("req-123");
            assertThat(node.get("externalTicketId").asString()).isEqualTo("TKT-1042");
            assertThat(node.get("customerEmail").asString()).isEqualTo("[REDACTED]");
            assertThat(node.get("reporterName").asString()).isEqualTo("[REDACTED]");
            assertThat(node.get("apiKey").asString()).isEqualTo("[REDACTED]");
            assertThat(jsonLine)
                    .doesNotContain("jane.doe@example.com")
                    .doesNotContain("Jane Doe")
                    .doesNotContain("bob@example.com")
                    .doesNotContain("555-0142")
                    .doesNotContain(bearerVal)
                    .doesNotContain(apiVal);
        } finally {
            context.stop();
        }
    }
}
