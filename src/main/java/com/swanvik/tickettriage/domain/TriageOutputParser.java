package com.swanvik.tickettriage.domain;

import com.swanvik.tickettriage.domain.TriageException.InvalidTriageOutputException;
import java.util.Locale;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Pure parser and schema validator for structured LLM triage output.
 */
public final class TriageOutputParser {

    private TriageOutputParser() {}

    public static TriageDecision parseAndValidate(String rawResponse, ObjectMapper objectMapper) {
        if (rawResponse == null || rawResponse.isBlank()) {
            throw new InvalidTriageOutputException("Model returned empty response");
        }
        String cleaned = stripMarkdownFences(rawResponse.trim());
        final JsonNode root;
        try {
            // Models sometimes add a sentence after the JSON; the fields below are still validated
            root = objectMapper
                    .reader()
                    .without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(cleaned);
        } catch (Exception ex) {
            throw new InvalidTriageOutputException("Model output is not valid JSON", ex);
        }
        if (!root.isObject()) {
            throw new InvalidTriageOutputException("Model output must be a JSON object");
        }

        TicketCategory category = parseEnum(root, "category", TicketCategory.class);
        TicketPriority priority = parseEnum(root, "priority", TicketPriority.class);
        CustomerSentiment sentiment = parseEnum(root, "sentiment", CustomerSentiment.class);

        JsonNode confNode = root.get("confidence");
        if (confNode == null || !confNode.isNumber()) {
            throw new InvalidTriageOutputException("Field 'confidence' must be a number");
        }
        double confidence = confNode.asDouble();
        if (Double.isNaN(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new InvalidTriageOutputException("Field 'confidence' must be between 0.0 and 1.0");
        }

        String reasoning = requireNonBlankText(root, "reasoning", 500);
        String draftReply = requireNonBlankText(root, "draftReply", 2000);

        return new TriageDecision(category, priority, sentiment, confidence, reasoning, draftReply);
    }

    private static String stripMarkdownFences(String text) {
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            int lastFence = text.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return text.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return text;
    }

    private static <E extends Enum<E>> E parseEnum(JsonNode root, String field, Class<E> enumType) {
        String value = requireNonBlankText(root, field, 64);
        try {
            return Enum.valueOf(enumType, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new InvalidTriageOutputException("Invalid value '" + value + "' for field '" + field + "'");
        }
    }

    private static String requireNonBlankText(JsonNode root, String field, int maxLen) {
        JsonNode node = root.get(field);
        if (node == null || !node.isString() || node.asString().isBlank()) {
            throw new InvalidTriageOutputException("Field '" + field + "' must be a non-blank string");
        }
        String text = node.asString().trim();
        if (text.length() > maxLen) {
            return text.substring(0, maxLen);
        }
        return text;
    }
}
