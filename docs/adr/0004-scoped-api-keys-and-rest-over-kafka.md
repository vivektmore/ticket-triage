# 0004. Synchronous REST + Scoped API Keys Instead of Kafka or OAuth2 in v1
- Status: Accepted
- Date: 2026-12-14

## Context
Publicly reachable cloud endpoints can burn LLM credits if unprotected, and webhook senders should not share credentials with support agents approving replies. At the same time, adding Kafka or an external OAuth2 IdP adds significant setup overhead for v1.

## Decision
Expose synchronous REST endpoints plus a single zero-build static Agent Queue UI. Protect `/api/v1/*` with a lightweight `OncePerRequestFilter` enforcing separate `INTAKE_API_KEY` (with a per-minute sliding-window rate limit) and `AGENT_API_KEY` scopes, leaving `/health` and Swagger UI public.

## Alternatives considered
- Unauthenticated endpoints: risks credit abuse on public ingress.
- Kafka + OAuth2/Entra ID: stronger for multi-service enterprise deployments, but unnecessary complexity for v1.

## Consequences
Fast `docker compose up`, safe cloud hosting, and clear separation of intake vs agent actions. Kafka intake and OAuth2/JWT can be layered in front of `TicketTriageService` later without altering core domain logic.
