# Ticket Triage — Swanvik Broadband

A Spring Boot service that classifies and prioritizes incoming broadband support tickets with an LLM, routes them to the right support queue with an agent-approvable draft reply, and falls back to deterministic rules when the model is unsure or unavailable.

## Before & After: 5 Incoming Tickets

| Ticket | Raw Customer Message | Category & Priority | Routed Queue | Draft First Reply (Pending Agent Approval) |
|---|---|---|---|---|
| `TKT-001` | *"No internet since 7am, red light on router. Elderly mother uses a medical alert device."* (`vulnerable=true`) | `OUTAGE` · **P1** | `NETWORK_OPS` | *"Hi, we have logged your outage report with priority P1 and routed it to our Network Operations team..."* |
| `TKT-013` | *"My bank statement shows two identical direct debit charges for December."* | `BILLING` · **P3** | `BILLING_DESK` | *"Hi, thank you for contacting Swanvik Broadband Billing. A specialist is reviewing your account statement..."* |
| `TKT-025` | *"Our 500 Mbps plan is crawling at 18 Mbps every evening with constant buffering."* | `SLOW_SPEED` · **P2** | `TECH_SUPPORT` | *"Hi, sorry to hear your connection is running slowly. Our Technical Support team is reviewing your line diagnostics..."* |
| `TKT-039` | *"We are moving home tomorrow and need to confirm our service transfer appointment."* | `MOVING_HOUSE` · **P2** | `MOVES_TEAM` | *"Hi, thanks for letting us know about your upcoming move. Our Home Moves team will verify fiber availability..."* |
| `TKT-055` | *"Do you offer a static IPv4 address add-on for residential fiber plans?"* (low confidence) | `OTHER` · **P4** | `NEEDS_HUMAN` | *"Hi, thank you for reaching out to Swanvik Broadband. A support advisor is reviewing your message..."* |

## What It Does

- **Structured LLM triage & routing:** Classifies incoming tickets into `OUTAGE`, `BILLING`, `SLOW_SPEED`, `MOVING_HOUSE`, `CANCELLATION`, or `OTHER`, assigns priority (`P1`–`P4`), sentiment, and team queue, and drafts a first reply.
- **Safety guardrails & confidence gating:** Deterministically escalates any outage ticket for a vulnerable customer to `P1` (even under prompt-injection attempts) and routes low-confidence outputs (`< 0.70`) to `NEEDS_HUMAN`.
- **Bounded retry + keyword fallback:** Validates model JSON strictly against the schema; malformed output or timeouts trigger one retry (with a correction hint on schema errors), then fall back to deterministic keyword rules so tickets are never dropped.
- **Human-in-the-loop Agent Queue UI:** Zero-build console at `/` plus OpenAPI docs at `/swagger-ui.html` to filter queues, inspect the full audit trail, edit drafts, override category/priority/queue, and approve or reject replies.
- **Idempotency, scoped auth & audit trail:** Re-submitting the same `externalTicketId` returns the existing ticket without re-billing the model; separate `INTAKE_API_KEY` (rate-limited) and `AGENT_API_KEY` headers protect write endpoints; every model attempt and human decision is logged in Postgres with latency, tokens, and USD cost.

## Architecture

```mermaid
flowchart LR
    Webhook["Helpdesk Webhook"] -->|POST /api/v1/tickets + INTAKE_API_KEY| Auth["ApiKeyAuthFilter + Rate Limiter"]
    AgentUI["Agent Queue UI / Swagger"] -->|GET/POST review + AGENT_API_KEY| Auth
    Auth --> API["TicketController"]
    API --> Service["TicketTriageService (@Transactional)"]
    Service -->|Idempotency + Audit| DB[(Postgres + Flyway)]
    Service --> ClientIF["TriageModelClient"]
    ClientIF -->|Prod| Azure["Azure OpenAI (Spring AI)"]
    ClientIF -->|Local| Ollama["Ollama (Spring AI)"]
    ClientIF -->|CI / Offline| Fake["FakeTriageClient"]
    Service -->|Schema check + 1 retry| Parser["TriageOutputParser"]
    Parser -->|2nd failure / timeout| Rules["TicketRules (Keyword Fallback + P1 Guardrail)"]
    Service -->|Save ticket + append audit| DB
```

`TicketController` validates inputs at the edge behind `ApiKeyAuthFilter` and delegates to `TicketTriageService`. All classification guardrails, routing, schema validation, and keyword fallback logic live as pure functions in `domain/`, keeping Postgres and Spring AI I/O isolated at the boundaries.

## Quick Start

```powershell
cp .env.example .env
docker compose up --build -d
curl http://localhost:8080/health
```

Open `http://localhost:8080/` for the Agent Queue UI (pre-configured with the local keys from `.env.example`) or `http://localhost:8080/swagger-ui.html` for OpenAPI docs. To run against local Ollama instead of the default zero-key offline provider, set `TRIAGE_LLM_PROVIDER=ollama` and `SPRING_AI_CHAT_MODEL=ollama` in `.env`, then run `docker compose --profile ollama up --build -d`.

## What Breaks and How It Is Handled

| Failure Mode | Handling Strategy |
|---|---|
| Malformed JSON or invalid enum from LLM | `TriageOutputParser` rejects output → retries model once with a schema correction hint → falls back to `TicketRules.classifyWithKeywordRules` (`fallbackUsed=true`). |
| LLM timeout or provider outage | Bounded `TRIAGE_MODEL_TIMEOUT_MS` (default 15s) → retries once → keyword-rules fallback; every attempt is logged to `triage_audit_log`. |
| Low-confidence classification | Confidence below `TRIAGE_CONFIDENCE_THRESHOLD` (`0.70`) routes to `NEEDS_HUMAN` with status `NEEDS_HUMAN` for agent review and optional override. |
| Prompt injection or under-prioritized vulnerable outage | `TicketRules.applySafetyGuardrails` deterministically forces `OUTAGE` + `P1` whenever `vulnerableCustomer=true` and an outage signal is present. |
| Duplicate webhook delivery | Unique constraint on `tickets.external_ticket_id` returns `200 OK` (`duplicateIntake=true`) without triggering a second LLM call. |
| Unauthorized caller or traffic spike | `ApiKeyAuthFilter` enforces separate `INTAKE_API_KEY` / `AGENT_API_KEY` scopes (`401`/`403`) and caps intake via a per-minute sliding-window rate limiter (`429`). |

## Evaluation & Quality Numbers

Two labeled sets of synthetic Swanvik Broadband tickets in `src/test/resources/evals/`:

- **Core set** (`tickets-60.json`, 60 tickets): one clear example of each category, vulnerable-customer P1 outages and prompt-injection attempts. A regression gate in CI.
- **Hard set** (`tickets-hard-20.json`, 20 tickets): paraphrased outages with no obvious keywords, misleading words ("not cancelling", "thanks for fixing the outage"), mixed intents and an injection attempt. It shows where keyword rules stop working and the model has to.

| Classifier | Set | Category Accuracy | P1 Recall | Fallback Rate | p95 Latency | Avg Cost / Ticket | Measured |
|---|---|---|---|---|---|---|---|
| Keyword-rules baseline (offline, runs in CI via `mvn verify`) | Core | 100.0% (60/60) | 100.0% (12/12) | n/a | < 10 ms | $0 (no model) | 2026-12-14 |
| Keyword-rules baseline (offline, runs in CI via `mvn verify`) | Hard | 5.0% (1/20) | 0.0% (0/6) | n/a | < 10 ms | $0 (no model) | 2026-12-14 |
| Azure OpenAI `gpt-6.2-sol-2026-11-17` (`mvn test -Plive-eval`) | Core | 100.0% (60/60) | 100.0% (12/12) | 0.0% | 2513 ms | not priced* | 2026-12-14 |
| Azure OpenAI `gpt-6.2-sol-2026-11-17` (`mvn test -Plive-eval`) | Hard | not run yet | not run yet | | | | |

The core set was written alongside the keyword rules, so the baseline's 100% there only proves the fallback and the P1 guardrail work; the hard set is the fairer test of a classifier.

*\*The live run priced tokens at the default rates in `.env.example`, which are not this model's prices, so its cost is left out until a rerun with `TRIAGE_INPUT_COST_PER_1K_USD` and `TRIAGE_OUTPUT_COST_PER_1K_USD` set to the deployment's prices.*

## Tech Stack

- **Runtime:** Java 21, Spring Boot 3.4, Spring AI 1.1 (`Azure OpenAI` ↔ `Ollama`), springdoc OpenAPI 3
- **Data:** PostgreSQL 16, Spring Data JPA, Flyway
- **Testing & Evals:** JUnit 5, Testcontainers (Postgres), MockMvc, JaCoCo, dual-mode 60-ticket eval harness
- **Operations:** Multi-stage non-root Docker image, Docker Compose, GitHub Actions (`gitleaks`, CI, OIDC Azure deploy), Terraform (Azure Container Apps, `min_replicas = 0`)

## Project Structure

```text
ticket-triage/
├── src/main/java/com/swanvik/tickettriage/
│   ├── config/        # Validated 12-factor properties, LLM wiring, OpenAPI security scheme
│   ├── domain/        # Pure rules, JSON schema validator, enums, typed exceptions
│   ├── model/         # TriageModelClient strategy (Spring AI + offline fake)
│   ├── persistence/   # JPA entities & repositories (tickets + append-only audit log)
│   ├── service/       # Transactional intake, idempotency, retry/fallback, agent review
│   └── web/           # REST controller, DTOs, scoped API-key/rate-limit filter, ProblemDetail errors
├── src/main/resources/
│   ├── static/        # Zero-build Agent Queue UI (index.html)
│   ├── prompts/       # Versioned prompt files (triage-v1.txt)
│   └── db/migration/  # Flyway SQL migrations
├── src/test/          # Unit, filter, service, Testcontainers integration, and 60-ticket evals
├── infra/             # Minimal Terraform for Azure Container Apps (scale-to-zero)
└── docs/adr/          # Architecture Decision Records (MADR-lite)
```

## Design Decisions

- [0001 — Swappable LLM Provider via Spring AI](docs/adr/0001-spring-ai-provider-abstraction.md): Azure OpenAI in prod, Ollama locally, offline fake in CI.
- [0002 — Retry Once, Then Keyword Fallback](docs/adr/0002-retry-once-then-keyword-fallback.md): Strict schema validation, bounded retries, deterministic fallback, and P1 safety guardrail.
- [0003 — Postgres Idempotency & Audit Log](docs/adr/0003-postgres-idempotency-and-audit-log.md): Single transactional store for tickets, uniqueness, and model/human telemetry.
- [0004 — Scoped API Keys & Synchronous REST Over Kafka](docs/adr/0004-scoped-api-keys-and-rest-over-kafka.md): Safe public deployment and fast local startup without Kafka or OAuth2 overhead in v1.

## Possible Next Steps

- **Event-driven intake via Kafka or Azure Service Bus** ahead of `TicketTriageService` for high-volume burst smoothing.
- **Direct helpdesk connectors** (Zendesk, Freshdesk, Dynamics 365) to dispatch approved replies automatically.
- **OAuth2 / Microsoft Entra ID authentication** replacing static API keys for multi-team enterprise deployments.
- **Prompt A/B comparison** across `triage-v1` and `triage-v2` using the `triage_audit_log` metrics table.

---

*Swanvik Broadband is a fictional home internet provider used as the reference business; all data is synthetic.*

**Hire me / Contact:** [LinkedIn](https://www.linkedin.com/in/vivektmore/) · vivektmore@gmail.com
