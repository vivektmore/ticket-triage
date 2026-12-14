package com.swanvik.tickettriage.model;

/**
 * Swappable LLM provider boundary (Azure OpenAI / Ollama via Spring AI, or FakeTriageClient for CI/evals).
 */
public interface TriageModelClient {

    ModelResult classify(String systemPrompt, String userMessage);
}
