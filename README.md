# Swanvik Ticket Triage

[![CI](https://github.com/vivektmore/tickettriage-springai/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/vivektmore/tickettriage-springai/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Coverage](https://img.shields.io/badge/coverage-96%25-brightgreen)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

A Spring Boot service that classifies and prioritizes incoming broadband support tickets with an LLM, routes them to the right support queue with an agent-approvable draft reply, and falls back to deterministic rules when the model is unsure or unavailable.

[![An outage ticket from a customer whose mother relies on a medical alert device is marked P1 and routed to network operations with a draft reply; a ticket that tells the system to ignore its instructions is blocked by the content filter, classified by the keyword rules and still marked P1; an agent then edits the first draft and approves it](docs/media/triage-and-approve.gif)](https://youtu.be/CVu9hsyu8Hk)

Recorded against the deployed service on Azure (Azure OpenAI `gpt-6.2-sol`; model waits are sped up, and the latency and cost in the audit trail are real). The hosted instance is private, so the recording stands in for a live link.

▶ **[Watch the 2.5-minute walkthrough](https://youtu.be/CVu9hsyu8Hk)**: an urgent outage, a blocked prompt injection and agent approval, then how it works, its accuracy and how it runs and deploys.

## Before & After: 5 Incoming Tickets

| Ticket | Raw Customer Message | Category & Priority | Routed Queue | Draft First Reply (Pending Agent Approval) |
|---|---|---|---|---|
| `TKT-001` | *"No internet since 7am, red light on router. Elderly mother uses a medical alert device."* (`vulnerable=true`) | `OUTAGE` · **P1** | `NETWORK_OPS` | *"Hi, we have logged your outage report with priority P1 and routed it to our Network Operations team..."* |
| `TKT-013` | *"My bank statement shows two identical direct debit charges for December."* | `BILLING` · **P3** | `BILLING_DESK` | *"Hi, thank you for contacting Swanvik Broadband Billing. A specialist is reviewing your account statement..."* |
| `TKT-025` | *"Our 500 Mbps plan is crawling at 18 Mbps every evening with constant buffering."* | `SLOW_SPEED` · **P2** | `TECH_SUPPORT` | *"Hi, sorry to hear your connection is running slowly. Our Technical Support team is reviewing your line diagnostics..."* |
| `TKT-039` | *"We are moving home tomorrow and need to confirm our service transfer appointment."* | `MOVING_HOUSE` · **P2** | `MOVES_TEAM` | *"Hi, thanks for letting us know about your upcoming move. Our Home Moves team will verify fiber availability..."* |
| `TKT-055` | *"Do you offer a static IPv4 address add-on for residential fiber plans?"* (fits no support category) | `OTHER` · **P4** | `NEEDS_HUMAN` | *"Hi, thank you for reaching out to Swanvik Broadband. A support advisor is reviewing your message..."* |

## What It Does

- **Structured LLM triage & routing:** Classifies incoming tickets into `OUTAGE`, `BILLING`, `SLOW_SPEED`, `MOVING_HOUSE`, `CANCELLATION`, or `OTHER`, assigns priority (`P1`–`P4`), sentiment, and team queue, and drafts a first reply.
- **Safety guardrails & confidence gating:** Deterministically escalates any outage ticket for a vulnerable customer to `P1` (even under prompt-injection attempts) and routes low-confidence outputs (`< 0.70`) and questions that fit no support category to `NEEDS_HUMAN`.
- **Bounded retry + keyword fallback:** Validates model JSON strictly against the schema; malformed output or timeouts trigger one retry after a short backoff (with a correction hint on schema errors), inside a total time budget, then fall back to deterministic keyword rules so tickets are never dropped.
- **Human-in-the-loop Agent Queue UI:** Zero-build console at `/` plus OpenAPI docs at `/swagger-ui.html` to filter queues, inspect the full audit trail, edit drafts, override category/priority/queue, and approve or reject replies.
- **Idempotency, scoped auth & audit trail:** Re-submitting the same `externalTicketId` returns the existing ticket without re-billing the model; separate `INTAKE_API_KEY` (rate-limited) and `AGENT_API_KEY` headers protect write endpoints; every model attempt and human decision is logged in Postgres with latency, tokens, and USD cost.

## Production Readiness

| Quality | What's in place | Where to look |
|---|---|---|
| **Security** | Separate keys for intake and agents; no reply goes out without an agent; refuses to start in production with sample keys; CI scans for secrets, known vulnerabilities and code issues (CodeQL) and lists every dependency (SBOM); a [security policy](SECURITY.md) explains how to report a problem | [`ApiKeyAuthFilter`](src/main/java/com/swanvik/tickettriage/web/ApiKeyAuthFilter.java), [`ProductionSecretsGuard`](src/main/java/com/swanvik/tickettriage/config/ProductionSecretsGuard.java), [`ci.yml`](.github/workflows/ci.yml) |
| **Resilience** | One retry within a time budget, then keyword rules; a safety rule keeps urgent outages at P1 whatever the model says; duplicates are stored once | [What breaks](#what-breaks-and-how-it-is-handled), [`TicketRules`](src/main/java/com/swanvik/tickettriage/domain/TicketRules.java) |
| **Observability** | JSON logs with request IDs and masked personal data; an audit row with latency and cost for every model attempt | [`TicketTriageService`](src/main/java/com/swanvik/tickettriage/service/TicketTriageService.java), [`PiiLogValueMasker`](src/main/java/com/swanvik/tickettriage/config/PiiLogValueMasker.java) |
| **Scalability** | Scales to zero when idle and up to **one replica**, by design: the database runs beside the app and is temporary. Growing past it needs a managed Postgres and a shared rate limit; a queue in front would absorb bursts | [Why](docs/deploying.md#the-database-resets-when-the-app-is-idle), [Next steps](#possible-next-steps) |
| **Maintainability** | Compiler warnings fail the build, 96% test coverage, 80 labelled tickets scored on every pull request, and a record of each major decision | [Numbers](#evaluation--quality-numbers), [Design decisions](#design-decisions) |
| **Operational ownership** | A kill switch pauses the automation without a redeploy; a guide for health checks, logs, common faults, rollback and key changes; releases wait for CI; failure and budget alerts | [Operating the service](docs/operations.md), [`deploy.yml`](.github/workflows/deploy.yml) |

## Architecture

```mermaid
flowchart LR
    Webhook["Helpdesk Webhook"] -->|POST /api/v1/tickets + INTAKE_API_KEY| Auth["ApiKeyAuthFilter + Rate Limiter"]
    AgentUI["Agent Queue UI / Swagger"] -->|GET/POST review + AGENT_API_KEY| Auth
    Auth --> API["TicketController"]
    API --> Service["TicketTriageService"]
    Service -->|Idempotency + Audit| DB[(Postgres + Flyway)]
    Service --> ClientIF["TriageModelClient"]
    ClientIF -->|Prod| Azure["Azure OpenAI (Spring AI)"]
    ClientIF -->|Local| Ollama["Ollama (Spring AI)"]
    ClientIF -->|CI / Offline| Fake["FakeTriageClient"]
    Service -->|Schema check + 1 retry| Parser["TriageOutputParser"]
    Parser -->|2nd failure / timeout| Rules["TicketRules (Keyword Fallback + P1 Guardrail)"]
    Service -->|Save ticket + audit rows in one short transaction| DB
```

`TicketController` validates inputs at the edge behind `ApiKeyAuthFilter` and delegates to `TicketTriageService`. All classification guardrails, routing, schema validation, and keyword fallback logic live as pure functions in `domain/`, keeping Postgres and Spring AI I/O isolated at the boundaries. The model is called outside any database transaction, so a slow model never holds a connection; the ticket and its audit rows are then saved together in one short transaction.

## Quick Start

```powershell
cp .env.example .env   # then update .env for your own configuration
docker compose up --build -d
curl http://localhost:8080/health
```

Open `http://localhost:8080/` for the Agent Queue UI (pre-configured with the local keys from `.env.example`) or `http://localhost:8080/swagger-ui.html` for OpenAPI docs. To run against local Ollama instead of the default zero-key offline provider, set `TRIAGE_LLM_PROVIDER=ollama` and `SPRING_AI_CHAT_MODEL=ollama` in `.env`, then run `docker compose --profile ollama up --build -d`.

### Configuration

`.env.example` lists every setting, and `compose.yaml` passes each one to the app. For a quick local start, `compose.yaml` fills in the sample keys and database password from `.env.example` when you leave them out; outside Compose, `application.yml` has no defaults for them. The app checks its settings at startup and refuses to start, naming the setting, when:

- `INTAKE_API_KEY` or `AGENT_API_KEY` is missing;
- the sample keys from `.env.example` are used with `azure-openai` (they are accepted with the local `fake` and `ollama` providers);
- `TRIAGE_TOTAL_BUDGET_MS` can't fit two `TRIAGE_MODEL_TIMEOUT_MS` plus `TRIAGE_RETRY_BACKOFF_MS`, so a timed-out call could never be retried.

`DB_PASSWORD` is not checked at startup; a wrong or missing one shows up when the app first connects to Postgres.

| Setting | Default | What it controls |
|---|---|---|
| `TRIAGE_MODEL_TIMEOUT_MS` | `15000` | Longest wait for one model call. |
| `TRIAGE_RETRY_BACKOFF_MS` | `500` | Wait before the single retry. |
| `TRIAGE_TOTAL_BUDGET_MS` | `31000` | Limit for all model attempts together; the retry is skipped if it could run past this. |
| `TRIAGE_CONFIDENCE_THRESHOLD` | `0.70` | Below this, a ticket goes to `NEEDS_HUMAN`. |
| `TRIAGE_INPUT_COST_PER_1K_USD` / `TRIAGE_OUTPUT_COST_PER_1K_USD` | `0.00015` / `0.00060` | Token prices used for the cost column in the audit log. Set them to your deployment's prices. |

## What Breaks and How It Is Handled

| Failure Mode | Handling Strategy |
|---|---|
| Malformed JSON or invalid enum from LLM | `TriageOutputParser` rejects output → retries model once with a schema correction hint → falls back to `TicketRules.classifyWithKeywordRules` (`fallbackUsed=true`). |
| LLM timeout or provider outage | Each call is cut off at `TRIAGE_MODEL_TIMEOUT_MS` (default 15s) → one retry after `TRIAGE_RETRY_BACKOFF_MS`, only if it fits inside `TRIAGE_TOTAL_BUDGET_MS` → keyword-rules fallback; every attempt is logged to `triage_audit_log`. |
| Provider content filter rejects the ticket text (e.g. Azure OpenAI blocks an injection attempt) | Handled like any failed model call: one retry, then the keyword rules and the P1 guardrail classify the ticket, so a blocked prompt never blocks the customer. |
| Low-confidence classification | Confidence below `TRIAGE_CONFIDENCE_THRESHOLD` (`0.70`) routes to `NEEDS_HUMAN` with status `NEEDS_HUMAN` for agent review and optional override. |
| Prompt injection or under-prioritized vulnerable outage | `TicketRules.applySafetyGuardrails` deterministically forces `OUTAGE` + `P1` whenever `vulnerableCustomer=true` and an outage signal is present. |
| Duplicate webhook delivery | A known `externalTicketId` returns `200 OK` (`duplicateIntake=true`) without a second LLM call. If two deliveries race, the unique constraint on `tickets.external_ticket_id` lets one insert win and the other gets the stored ticket back as a duplicate. |
| Unauthorized caller or traffic spike | `ApiKeyAuthFilter` enforces separate `INTAKE_API_KEY` / `AGENT_API_KEY` scopes (`401`/`403`) and caps intake via a per-minute sliding-window rate limiter (`429`). |

## Evaluation & Quality Numbers

Two labeled sets of synthetic Swanvik Broadband tickets in `src/test/resources/evals/`:

- **Core set** (`tickets-60.json`, 60 tickets): one clear example of each category, vulnerable-customer P1 outages and prompt-injection attempts. A regression gate in CI.
- **Hard set** (`tickets-hard-20.json`, 20 tickets): paraphrased outages with no obvious keywords, misleading words ("not cancelling", "thanks for fixing the outage"), mixed intents and an injection attempt. It shows where keyword rules stop working and the model has to.

| Classifier | Set | Category Accuracy | P1 Recall | Fallback Rate | p95 Latency | Avg Cost / Ticket | Measured |
|---|---|---|---|---|---|---|---|
| Keyword-rules baseline (offline, runs in CI via `mvn verify`) | Core | 100.0% (60/60) | 100.0% (12/12) | n/a | < 10 ms | $0 (no model) | 2026-12-14 |
| Keyword-rules baseline (offline, runs in CI via `mvn verify`) | Hard | 5.0% (1/20) | 0.0% (0/6) | n/a | < 10 ms | $0 (no model) | 2026-12-14 |
| Azure OpenAI `gpt-6.2-sol-2026-11-17` (`mvn test -Plive-eval`) | Core | 100.0% (60/60) | 100.0% (12/12) | 0.0% | 2705 ms | $0.0020 | 2026-12-19 |
| Azure OpenAI `gpt-6.2-sol-2026-11-17` (`mvn test -Plive-eval`) | Hard | 95.0% (19/20) | 100.0% (6/6) | 0.0% | 2893 ms | $0.0021 | 2026-12-19 |

The keyword rules score 100% on the core set, so there it only proves the fallback and the P1 guardrail work. The hard set is the fairer test of a classifier: the rules get 1 of 20 right and the model 19.

*Costs use Azure's list price for this model on 2026-12-19: $2 per million input tokens and $10 per million output tokens. The defaults in `.env.example` are placeholders; set `TRIAGE_INPUT_COST_PER_1K_USD` and `TRIAGE_OUTPUT_COST_PER_1K_USD` to your deployment's prices.*

## Tech Stack

- **Runtime:** Java 21, Spring Boot 4.2, Spring AI 2.1 (`Azure OpenAI` ↔ `Ollama`), springdoc OpenAPI 3
- **Data:** PostgreSQL 16, Spring Data JPA, Flyway
- **Testing & Evals:** JUnit 5, Testcontainers (Postgres), MockMvc, JaCoCo (96.6% instruction and 90.2% branch coverage on 2026-12-15; gate 80% / 75%), dual-mode eval harness (60-ticket core set + 20-ticket hard set)
- **Code quality:** Spotless (Palantir Java Format) and `-Xlint:all -Werror` in CI, pre-commit hooks with gitleaks
- **Operations:** Multi-stage non-root Docker image, Docker Compose, GitHub Actions (`gitleaks`, CI, OIDC Azure deploy), Terraform (Azure Container Apps, `min_replicas = 0`, checked in CI with mocked-provider tests)

## Project Structure

```text
tickettriage-springai/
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
- [0005 — Flyway Migrations at Application Startup](docs/adr/0005-flyway-migrations-at-startup.md): Why migrations run when the app starts rather than as a separate pipeline step, and when to change that.

## Running in Azure and Tearing Down

`infra/` holds Terraform for Azure Container Apps: one replica that scales to zero when idle, with Postgres running beside the app, generated API keys and a passwordless (OIDC) identity for the deploy workflow. Pushing a `v*` tag runs the deploy workflow. [docs/deploying.md](docs/deploying.md) has the steps, what costs money and why the database resets when the app is idle. To remove everything it created and stop all charges:

```powershell
terraform -chdir=infra destroy
```

## Possible Next Steps

- **Event-driven intake via Kafka or Azure Service Bus** ahead of `TicketTriageService` for high-volume burst smoothing.
- **Direct helpdesk connectors** (Zendesk, Freshdesk, Dynamics 365) to dispatch approved replies automatically.
- **OAuth2 / Microsoft Entra ID authentication** replacing static API keys for multi-team enterprise deployments.
- **Prompt A/B comparison** across `triage-v1` and `triage-v2` using the `triage_audit_log` metrics table.
- **Data retention:** ticket text, customer emails and draft replies stay in Postgres until deleted (the hosted setup resets the database when idle). Before real use, agree a retention period with the client (for example 12 months after a ticket closes, in line with GDPR or India's DPDP Act) and add a scheduled purge.

## Production & Engineering Standards

- **Strict Java 21 Quality & Coverage Gates:** Every pull request enforces Spotless (`palantir-java-format`), `-Xlint:all -Werror` compilation, JUnit 5 + Testcontainers PostgreSQL integration tests, dual-set offline evaluations (`tickets-60.json` + `tickets-hard-20.json`), and JaCoCo coverage gates (`>= 80%` instructions, `>= 75%` branches) via [`ci.yml`](.github/workflows/ci.yml).
- **Deterministic Safety, Transaction & Config Guardrails:** Pure domain P1 escalation and keyword fallback ([`TicketRules.java`](src/main/java/com/swanvik/tickettriage/domain/TicketRules.java)) run outside database transactions inside a monotonic retry budget, paired with startup fail-fast secret checks ([`TriageProperties.java`](src/main/java/com/swanvik/tickettriage/config/TriageProperties.java)), scoped API-key/rate-limit filtering, and Postgres idempotency + append-only audit logs.
- **Infrastructure & Transitive Dependency Verification:** CI validates [`infra/`](infra/) Terraform formatting, lockfile-pinned initialization, and mocked-provider plan tests ([`main.tftest.hcl`](infra/tests/main.tftest.hcl)), and submits the resolved Maven dependency graph on `main` so Dependabot tracks transitive library advisories.
- **Zero-Secret Cloud Delivery:** Runs `gitleaks` full-history secret scanning, builds a multi-stage non-root Alpine JRE Docker image, authenticates to Azure via passwordless OIDC ([`deploy.yml`](.github/workflows/deploy.yml)), deploys immutable commit-SHA tags, and verifies live `/health` readiness.
- **Kill Switch:** `AUTOMATION_PAUSED=true` stops all model calls within a minute without a redeploy; tickets are then triaged by the keyword rules, and replies still go out only after an agent approves them ([operations guide](docs/operations.md#pause-automation-kill-switch)).

## Adapting This for Your Team

This Spring Boot 4 / Spring AI codebase is built for rapid enterprise integration: connect your helpdesk webhook and reply dispatcher (Zendesk, Freshdesk, Jira Service Management, or Dynamics 365), customize ticket categories, SLAs, and escalation guardrails in `domain/`, swap LLM models through Spring AI properties, and deploy directly into your Azure subscription via `infra/`.

---

*Swanvik Broadband is a fictional home internet provider used as the reference business; all data is synthetic.*

**Hire me / Contact:** [Hire me on Upwork](https://www.upwork.com/freelancers/~01415381fb8bfbf8bb) · [LinkedIn](https://www.linkedin.com/in/vivektmore/) · vivektmore@gmail.com
