# CLAUDE.md

Spring Boot 3 (Java 21) support ticket triage service for **Swanvik Broadband** using Spring AI (Azure OpenAI or Ollama), deterministic keyword fallback, Postgres + Flyway, and a zero-build Agent Queue UI.
Swanvik Broadband is a fictional home internet provider used as the reference business; all data is synthetic.

## Commands (Windows / PowerShell)
- Run unit, Testcontainers integration, 60-ticket offline evals + JaCoCo gate: `mvn verify`
- Run manual 60-ticket live eval (Azure OpenAI or Ollama): `mvn test -Plive-eval`
- Start locally (zero-key offline provider): `docker compose up --build -d`
- Start locally with Ollama: `docker compose --profile ollama up --build -d`
- Build container image: `docker build -t ticket-triage:local .`

## Layout
- `src/main/java/com/swanvik/tickettriage/domain/` — Pure rules (`TicketRules`), JSON schema parser, enums, typed exceptions
- `src/main/java/com/swanvik/tickettriage/model/` — `TriageModelClient` (`SpringAiTriageClient`, `FakeTriageClient`)
- `src/main/java/com/swanvik/tickettriage/persistence/` — JPA entities/repositories (`tickets`, `triage_audit_log`)
- `src/main/java/com/swanvik/tickettriage/service/` — Transactional intake, idempotency, retry-once + fallback, agent review/override
- `src/main/java/com/swanvik/tickettriage/web/` — REST controller, DTOs, `ApiKeyAuthFilter`, `RequestCorrelationFilter`, `ApiExceptionHandler`
- `src/main/resources/static/index.html` — Zero-build Agent Queue UI
- `src/main/resources/prompts/` — Versioned prompt files (`triage-v1.txt`)
- `src/main/resources/db/migration/` — Flyway SQL migrations
- `src/test/resources/evals/` — 60 labeled synthetic tickets (including vulnerable P1 & prompt-injection cases)
- `infra/` — Minimal Terraform for Azure Container Apps (`min_replicas = 0`)
- `docs/adr/` — Architecture Decision Records (MADR-lite)

## Conventions
- Keep business rules pure in `domain/TicketRules.java` so they unit-test without mocks.
- Never call live LLMs in default CI (`mvn verify` excludes `@Tag("live-eval")`).
- Always enforce P1 escalation for vulnerable customers reporting an outage regardless of model output.
- Every model attempt, fallback, and human review/override must append a row to `triage_audit_log`.
- Keep `INTAKE_API_KEY` (intake only, rate-limited) and `AGENT_API_KEY` (queue/detail/review) strictly separated.

## Don'ts
- Never commit secrets, `.env`, large MP4s (`media-src/` is git-ignored), or Terraform state/tfvars.
- Never edit applied Flyway migrations; add `V2__*.sql` instead.
- Never use real customer data; synthetic fixtures use `example.com` emails and `555-01xx` phone numbers only.
- Do not add Kafka or extra microservices in v1.

## Definition of Done
- `mvn verify` passes (unit, Testcontainers Postgres, 60-ticket offline evals, JaCoCo >= 80% instructions / >= 75% branches).
- Update `README.md` or `docs/adr/` whenever behavior or architecture decisions change.
