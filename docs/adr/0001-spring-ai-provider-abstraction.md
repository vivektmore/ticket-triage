# 0001. Swappable LLM Provider via Spring AI and `TriageModelClient`
- Status: Accepted
- Date: 2026-12-14

## Context
The service must run against Azure OpenAI in production, local Ollama for zero-cost local execution, and a deterministic offline client in CI without cloud API keys.

## Decision
Define a narrow `TriageModelClient` interface with two implementations: `SpringAiTriageClient` (wrapping Spring AI's `ChatModel` for Azure OpenAI or Ollama with a bounded timeout) and `FakeTriageClient` for CI and offline evaluation.

## Alternatives considered
- Direct Azure SDK calls: locks local runs and CI to Azure credentials.
- Mocking Spring AI `ChatModel` across every test: couples tests to framework internals.

## Consequences
CI and `docker compose up` work immediately without keys. Switching between Azure OpenAI and Ollama is a pure environment-variable change.

Spring AI 2 has no separate Azure OpenAI client, so since 2026-12-15 Azure is reached through its OpenAI client in Microsoft Foundry mode (`TRIAGE_LLM_PROVIDER=azure-openai` with `SPRING_AI_CHAT_MODEL=openai`). `AzureOpenAiClientIntegrationTest` checks the deployment, key and token limit that client sends, against a local stub.
