package com.swanvik.tickettriage.domain;

public enum AuditOutcome {
    SUCCESS,
    INVALID_OUTPUT,
    MODEL_ERROR,
    FALLBACK,
    AGENT_APPROVED,
    AGENT_REJECTED,
    AGENT_OVERRIDDEN
}
