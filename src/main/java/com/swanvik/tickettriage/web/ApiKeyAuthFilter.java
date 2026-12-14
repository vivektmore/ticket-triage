package com.swanvik.tickettriage.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swanvik.tickettriage.config.TriageProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Enforces scoped API keys (INTAKE_API_KEY vs AGENT_API_KEY) and a sliding-window rate limit on ticket intake.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    public static final String API_KEY_HEADER = "X-API-Key";
    private static final long WINDOW_MILLIS = 60_000L;

    private final TriageProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Deque<Long> intakeTimestamps = new ArrayDeque<>();

    @Autowired
    public ApiKeyAuthFilter(TriageProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, Clock.systemUTC());
    }

    ApiKeyAuthFilter(TriageProperties properties, ObjectMapper objectMapper, Clock clock) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!path.startsWith("/api/v1/")) {
            filterChain.doFilter(request, response);
            return;
        }

        String providedKey = request.getHeader(API_KEY_HEADER);
        if (providedKey == null || providedKey.isBlank()) {
            writeProblem(response, HttpStatus.UNAUTHORIZED, "Missing API Key", "Provide a valid X-API-Key header.");
            return;
        }

        boolean isIntakeRequest = HttpMethod.POST.matches(request.getMethod()) && "/api/v1/tickets".equals(path);

        if (isIntakeRequest) {
            if (constantTimeEquals(providedKey, properties.intakeApiKey())) {
                if (!allowIntakeRequest()) {
                    writeProblem(
                            response,
                            HttpStatus.TOO_MANY_REQUESTS,
                            "Rate Limit Exceeded",
                            "Intake rate limit of " + properties.intakeRateLimitPerMinute()
                                    + " requests/minute exceeded.");
                    return;
                }
                filterChain.doFilter(request, response);
                return;
            }
            if (constantTimeEquals(providedKey, properties.agentApiKey())) {
                writeProblem(
                        response, HttpStatus.FORBIDDEN, "Insufficient Scope", "Ticket intake requires INTAKE_API_KEY.");
                return;
            }
            writeProblem(
                    response, HttpStatus.UNAUTHORIZED, "Invalid API Key", "The supplied X-API-Key is not recognized.");
            return;
        }

        if (constantTimeEquals(providedKey, properties.agentApiKey())) {
            filterChain.doFilter(request, response);
            return;
        }
        if (constantTimeEquals(providedKey, properties.intakeApiKey())) {
            writeProblem(
                    response,
                    HttpStatus.FORBIDDEN,
                    "Insufficient Scope",
                    "Queue and review endpoints require AGENT_API_KEY.");
            return;
        }
        writeProblem(response, HttpStatus.UNAUTHORIZED, "Invalid API Key", "The supplied X-API-Key is not recognized.");
    }

    private synchronized boolean allowIntakeRequest() {
        long now = clock.millis();
        long cutoff = now - WINDOW_MILLIS;
        while (!intakeTimestamps.isEmpty() && intakeTimestamps.peekFirst() < cutoff) {
            intakeTimestamps.pollFirst();
        }
        if (intakeTimestamps.size() >= properties.intakeRateLimitPerMinute()) {
            return false;
        }
        intakeTimestamps.addLast(now);
        return true;
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private void writeProblem(HttpServletResponse response, HttpStatus status, String title, String detail)
            throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setProperty("timestamp", Instant.now(clock).toString());
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}
