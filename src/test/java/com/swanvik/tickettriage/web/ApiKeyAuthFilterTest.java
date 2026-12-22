package com.swanvik.tickettriage.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.swanvik.tickettriage.config.TriageProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

class ApiKeyAuthFilterTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final TriageProperties props = new TriageProperties(
            "fake",
            "triage-v1",
            0.70,
            5000,
            0,
            12000,
            512,
            0.00015,
            0.00060,
            "intake-secret",
            "agent-secret",
            2,
            false);

    @Test
    void allowsPublicHealthEndpointWithoutKey() throws Exception {
        ApiKeyAuthFilter filter = new ApiKeyAuthFilter(props, mapper);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/health");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, new MockFilterChain());

        assertThat(res.getStatus()).isEqualTo(200);
    }

    @Test
    void rejectsMissingKeyWith401AndCrossScopeKeyWith403() throws Exception {
        ApiKeyAuthFilter filter = new ApiKeyAuthFilter(props, mapper);

        MockHttpServletRequest noKey = new MockHttpServletRequest("POST", "/api/v1/tickets");
        MockHttpServletResponse res401 = new MockHttpServletResponse();
        filter.doFilter(noKey, res401, new MockFilterChain());
        assertThat(res401.getStatus()).isEqualTo(401);

        MockHttpServletRequest wrongScope = new MockHttpServletRequest("POST", "/api/v1/tickets");
        wrongScope.addHeader("X-API-Key", "agent-secret");
        MockHttpServletResponse res403 = new MockHttpServletResponse();
        filter.doFilter(wrongScope, res403, new MockFilterChain());
        assertThat(res403.getStatus()).isEqualTo(403);

        MockHttpServletRequest intakeOnQueue = new MockHttpServletRequest("GET", "/api/v1/tickets");
        intakeOnQueue.addHeader("X-API-Key", "intake-secret");
        MockHttpServletResponse res403Queue = new MockHttpServletResponse();
        filter.doFilter(intakeOnQueue, res403Queue, new MockFilterChain());
        assertThat(res403Queue.getStatus()).isEqualTo(403);
    }

    @Test
    void enforcesIntakeRateLimitWith429() throws Exception {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-14T10:00:00Z"), ZoneOffset.UTC);
        ApiKeyAuthFilter filter = new ApiKeyAuthFilter(props, mapper, fixedClock);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/tickets");
            req.addHeader("X-API-Key", "intake-secret");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertThat(res.getStatus()).isEqualTo(200);
        }

        MockHttpServletRequest third = new MockHttpServletRequest("POST", "/api/v1/tickets");
        third.addHeader("X-API-Key", "intake-secret");
        MockHttpServletResponse res429 = new MockHttpServletResponse();
        filter.doFilter(third, res429, new MockFilterChain());
        assertThat(res429.getStatus()).isEqualTo(429);
        assertThat(res429.getContentAsString()).contains("Rate Limit Exceeded");
    }

    @Test
    void rejectsUnknownKeysAndBlankKeysAndEvictsExpiredRateWindowEntries() throws Exception {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-14T10:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        ApiKeyAuthFilter filter = new ApiKeyAuthFilter(props, mapper, mutableClock);

        MockHttpServletRequest blankKey = new MockHttpServletRequest("POST", "/api/v1/tickets");
        blankKey.addHeader("X-API-Key", "   ");
        MockHttpServletResponse resBlank = new MockHttpServletResponse();
        filter.doFilter(blankKey, resBlank, new MockFilterChain());
        assertThat(resBlank.getStatus()).isEqualTo(401);

        MockHttpServletRequest badIntakeKey = new MockHttpServletRequest("POST", "/api/v1/tickets");
        badIntakeKey.addHeader("X-API-Key", "wrong-key");
        MockHttpServletResponse resBadIntake = new MockHttpServletResponse();
        filter.doFilter(badIntakeKey, resBadIntake, new MockFilterChain());
        assertThat(resBadIntake.getStatus()).isEqualTo(401);

        MockHttpServletRequest badQueueKey = new MockHttpServletRequest("GET", "/api/v1/tickets");
        badQueueKey.addHeader("X-API-Key", "wrong-key");
        MockHttpServletResponse resBadQueue = new MockHttpServletResponse();
        filter.doFilter(badQueueKey, resBadQueue, new MockFilterChain());
        assertThat(resBadQueue.getStatus()).isEqualTo(401);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/tickets");
            req.addHeader("X-API-Key", "intake-secret");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertThat(res.getStatus()).isEqualTo(200);
        }

        now.set(now.get().plus(Duration.ofSeconds(61)));
        MockHttpServletRequest afterWindow = new MockHttpServletRequest("POST", "/api/v1/tickets");
        afterWindow.addHeader("X-API-Key", "intake-secret");
        MockHttpServletResponse resOk = new MockHttpServletResponse();
        filter.doFilter(afterWindow, resOk, new MockFilterChain());
        assertThat(resOk.getStatus()).isEqualTo(200);
    }
}
