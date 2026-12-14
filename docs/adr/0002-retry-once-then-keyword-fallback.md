# 0002. Retry Once on Invalid Output, Then Deterministic Keyword Fallback
- Status: Accepted
- Date: 2026-12-14

## Context
LLMs occasionally return malformed JSON, unknown enum values, or time out under load. Support tickets cannot be dropped, and vulnerable customers experiencing an outage must always receive P1 handling.

## Decision
Validate every LLM response strictly in `TriageOutputParser`. On schema failure or model error, retry once (appending a concise schema correction hint on invalid JSON). If attempt 2 fails, classify via deterministic keyword rules (`TicketRules.classifyWithKeywordRules`) and always apply `TicketRules.applySafetyGuardrails` so vulnerable outages stay P1.

## Alternatives considered
- Fail intake with HTTP 502: drops tickets or pushes retry logic onto webhook senders.
- Unlimited retries: unbounded latency and token cost.

## Consequences
Intake stays resilient and bounded in cost/latency. Every attempt and fallback event is visible in `triage_audit_log`.
