package com.swanvik.tickettriage.model;

public record ModelResult(
        String rawJson,
        String modelName,
        int promptTokens,
        int completionTokens,
        long latencyMs
) {
}
