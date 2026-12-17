# 0005. Run Flyway Migrations at Application Startup
- Status: Accepted
- Date: 2026-12-14

## Context
Schema changes are Flyway SQL files in `src/main/resources/db/migration/`. They can run in two places: inside the application when it starts (Spring Boot's Flyway auto-configuration), or as a separate step in the deploy pipeline before the new revision takes traffic. A separate step keeps schema changes apart from code rollout and makes a failed migration visible on its own, but it needs database credentials and network access in the pipeline and one more job to maintain.

## Decision
Run migrations at startup. Spring Boot applies pending migrations before the application context finishes starting, so a revision serves no traffic until its schema is in place, and a failed migration stops that revision from starting while the previous one keeps serving. The schema has a single table pair (`tickets`, `triage_audit_log`) and changes rarely, and the Container App runs at most one replica, with Postgres beside it. Flyway takes a database lock while it migrates on PostgreSQL, so if replicas ever share a database and start together, one waits for the other and then finds nothing left to apply. Because the bundled database starts empty after every scale-to-zero, migrating at startup is also what recreates the schema.

## Alternatives considered
- Separate migration job in the deploy workflow: cleaner separation, but the pipeline would need database access and its own secrets, which is more to set up and secure than this service needs today.
- Hibernate `ddl-auto`: no reviewable migration history and unsafe against a shared database.

## Consequences
One less pipeline step and no database credentials in CI. Migrations must stay backward compatible with the revision still running (add columns before using them, never rename in place), because old and new revisions overlap during a rollout. Revisit this decision if the service grows to many replicas, if a migration becomes slow enough to delay startup noticeably, or if several services start sharing the database; at that point move migrations into a dedicated pipeline step.
