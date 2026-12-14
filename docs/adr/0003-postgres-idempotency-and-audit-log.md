# 0003. Postgres for Tickets, Idempotency, and Append-Only Audit Log
- Status: Accepted
- Date: 2026-12-14

## Context
Helpdesk webhooks retry deliveries, and support managers need an auditable record of both automated model decisions (model, prompt version, latency, cost) and human agent approvals/overrides.

## Decision
Use one Postgres database managed by Flyway. Enforce idempotent intake with a `UNIQUE` constraint on `tickets.external_ticket_id`, and append every model attempt, fallback, and human review/override to `triage_audit_log` in the same transaction.

## Alternatives considered
- Redis for idempotency keys: extra operational moving part without removing the need for durable uniqueness.
- Full external tracing stack: heavy infrastructure footprint for a single triage service.

## Consequences
Simple operations and atomic consistency between ticket state and audit history. Revisit if high volume later warrants table partitioning.
