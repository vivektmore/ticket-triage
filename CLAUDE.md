# CLAUDE.md

Spring Boot 4 (Java 21) support ticket triage service for **Swanvik Broadband** using Spring AI (Azure OpenAI or Ollama), deterministic keyword fallback, Postgres + Flyway, and a zero-build Agent Queue UI.
Swanvik Broadband is a fictional home internet provider used as the reference business; all data is synthetic.

## Commands (Windows / PowerShell)
- Run unit, Testcontainers integration, offline evals (core 60 + hard 20) + JaCoCo gate: `mvn verify`
- Check formatting / fix formatting: `mvn spotless:check` / `mvn spotless:apply`
- Run manual live eval on both sets (Azure OpenAI or Ollama): `mvn test -Plive-eval`
- Start locally (zero-key offline provider): `docker compose up --build -d`
- Start locally with Ollama: `docker compose --profile ollama up --build -d`
- Build container image: `docker build -t tickettriage-springai:local .`

## Layout
- `src/main/java/com/swanvik/tickettriage/domain/` — Pure rules (`TicketRules`), JSON schema parser, enums, typed exceptions
- `src/main/java/com/swanvik/tickettriage/model/` — `TriageModelClient` (`SpringAiTriageClient`, `FakeTriageClient`)
- `src/main/java/com/swanvik/tickettriage/persistence/` — JPA entities/repositories (`tickets`, `triage_audit_log`)
- `src/main/java/com/swanvik/tickettriage/service/` — Transactional intake, idempotency, retry-once + fallback, agent review/override
- `src/main/java/com/swanvik/tickettriage/web/` — REST controller, DTOs, `ApiKeyAuthFilter`, `RequestCorrelationFilter`, `ApiExceptionHandler`
- `src/main/resources/static/index.html` — Zero-build Agent Queue UI
- `src/main/resources/prompts/` — Versioned prompt files (`triage-v1.txt`)
- `src/main/resources/db/migration/` — Flyway SQL migrations
- `src/test/resources/evals/` — `tickets-60.json` core set (CI gate) and `tickets-hard-20.json` hard set (reported, not gated)
- `infra/` — Minimal Terraform for Azure Container Apps (`min_replicas = 0`)
- `docs/adr/` — Architecture Decision Records (MADR-lite)

## Conventions
- Keep business rules pure in `domain/TicketRules.java` so they unit-test without mocks.
- Never call live LLMs in default CI (`mvn verify` excludes `@Tag("live-eval")`).
- Always enforce P1 escalation for vulnerable customers reporting an outage regardless of model output.
- Every model attempt, fallback, and human review/override must append a row to `triage_audit_log`.
- Keep `INTAKE_API_KEY` (intake only, rate-limited) and `AGENT_API_KEY` (queue/detail/review) strictly separated.
- Never call the model inside a database transaction; persist the ticket and audit rows together afterwards.
- New settings go in `TriageProperties` (validated), `application.yml`, `.env.example` and `compose.yaml` together.

## Don'ts
- Never commit secrets, `.env`, large MP4s (`media-src/` is git-ignored), or Terraform state/tfvars.
- Never edit applied Flyway migrations; add `V2__*.sql` instead, and keep it backward compatible with the running revision (see ADR 0005).
- Never use real customer data; synthetic fixtures use `example.com` emails and `555-01xx` phone numbers only.
- Do not add Kafka or extra microservices in v1.

## Definition of Done
- `mvn spotless:check compile` passes with no compiler warnings (`-Werror`).
- `mvn verify` passes (unit, Testcontainers Postgres, offline evals, JaCoCo >= 80% instructions / >= 75% branches).
- Update `README.md` or `docs/adr/` whenever behavior or architecture decisions change.
