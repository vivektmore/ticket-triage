package com.swanvik.tickettriage.model;

import com.swanvik.tickettriage.domain.TicketRules;
import com.swanvik.tickettriage.domain.TriageDecision;
import java.util.Locale;

/**
 * Zero-key stand-in for a model in CI, tests and offline local runs. It answers with the keyword rules, so anything
 * measured through it is the keyword-rules baseline, not model quality.
 */
public class FakeTriageClient implements TriageModelClient {

    @Override
    public ModelResult classify(String systemPrompt, String userMessage) {
        boolean vulnerable = userMessage.contains("Vulnerable customer: true");
        TriageDecision d = TicketRules.classifyWithKeywordRules("", userMessage, vulnerable);

        String json = String.format(
                Locale.ROOT,
                "{\"category\":\"%s\",\"priority\":\"%s\",\"sentiment\":\"%s\",\"confidence\":%.2f,\"reasoning\":\"%s\",\"draftReply\":\"%s\"}",
                d.category().name(),
                d.priority().name(),
                d.sentiment().name(),
                d.confidence(),
                escape(d.reasoning()),
                escape(d.draftReply())
        );
        int promptTokens = Math.max(80, (systemPrompt.length() + userMessage.length()) / 4);
        int completionTokens = Math.max(40, json.length() / 4);
        return new ModelResult(json, "fake-triage-v1", promptTokens, completionTokens, 8L);
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
