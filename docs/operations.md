# Operating the service

What the owner of a running deployment checks and does. Setting it up is in
[deploying.md](deploying.md). Commands use the names fixed in
`infra/main.tf`.

## Who does what

The owner approves each release, holds `infra/terraform.tfvars` and the
Terraform state, and receives the budget emails. Support
agents work the queue: they approve each draft reply and decide the tickets marked "needs human".

## Health

| Address | Checks | Used by |
|---|---|---|
| `/health` | The app is up and the database answers; 503 if not | Startup probe, Docker, the deploy workflow |
| `/live` | The process responds | Liveness probe |

A failed liveness probe restarts the app. `/live` leaves the database out, because a restart
wouldn't bring the database back.

## What to look at

- **Logs:** one JSON object per line, with the request ID and ticket ID. Each ticket writes a
  `Triaged ticket` line, and each model call one with its latency, tokens and cost.
- **The `triage_audit_log` table:** every attempt, including failed ones, with the outcome.
- **The fallback rate:** many tickets with `fallback=true` mean the model isn't being used.

Follow the app's logs live:

```sh
az containerapp logs show --name ca-tickettriage-springai --resource-group rg-tickettriage-springai \
  --container app --follow
```

Or list the last day's warnings and errors, in the Log Analytics workspace `law-tickettriage-springai` (30 days are
kept):

```kusto
ContainerAppConsoleLogs_CL
| where TimeGenerated > ago(1d) and ContainerAppName_s == "ca-tickettriage-springai"
| extend entry = parse_json(Log_s)
| where tostring(entry.level) in ("WARN", "ERROR")
| project TimeGenerated, level = tostring(entry.level), message = tostring(entry.message)
```

## Alerts

Both go to `budget_contact_emails`:

- **Failures:** every 15 minutes, Azure searches the last 30 minutes of logs for a ticket that fell back to the keyword rules or an error.
  It sends one email when it finds any, then another when they stop. Failures in between send no
  further emails.
- **Budget:** at 50% and 100% of the monthly amount.

To see what set off the failure alert, run its search:

```kusto
ContainerAppConsoleLogs_CL
| where TimeGenerated > ago(1d) and ContainerAppName_s == "ca-tickettriage-springai"
| where Log_s contains '"level":"ERROR"'
    or Log_s contains 'fallback=true'
| project TimeGenerated, Log_s
```

The alert reads the app's own log. It can't see an app that doesn't start, or requests that never
reach it.

## When something is wrong

| Sign | Likely cause | What to do |
|---|---|---|
| `/health` answers 503 | The database container is down or still starting | Read its log: the command above with `--container postgres` |
| The first request takes long | The app was asleep and is starting | Wait; it sleeps when idle to save cost |
| Data has disappeared | The app restarted or went to sleep | Expected, see "Limits to know" |
| "Model unavailable" in the log | The model is down, over its limit, or the key is wrong | Tickets still get sorted by the keyword rules; check the key (below) |
| "Invalid LLM output" in the log, often | The model or its deployment changed | Run the evaluations before keeping the change |
| Many tickets need a person | Confidence is below `TRIAGE_CONFIDENCE_THRESHOLD` | Look at the tickets before changing the threshold |
| The helpdesk gets 429 | Intake passed its per-minute limit | Raise the limit only if the traffic is genuine |

## Pause automation (kill switch)

Set `AUTOMATION_PAUSED=true` to stop automated actions within about a minute, without building or deploying a new image.

- **What stops:** the model is never called: every new ticket is triaged by the keyword rules (the same path as when the model is down), marked as a fallback in the audit log, and its draft reply still needs an agent's approval.
- **What keeps working:** intake, the urgent-outage safety rule, agent review and approval, listings and the health check.

In Azure, change the setting on the running app (this starts a new revision of the same image):

```bash
az containerapp update --name <app-name> --resource-group <resource-group> \
  --set-env-vars AUTOMATION_PAUSED=true
```

Also set `automation_paused = true` in your `terraform.tfvars`, so the next `terraform apply` keeps it paused. Set both back to `false` to resume. `GET /health` reports `"automation": "paused"` while the switch is on.

## Rolling back

Every release has an image tagged with its commit. Point the app at the last good one:

```sh
az containerapp update --name ca-tickettriage-springai --resource-group rg-tickettriage-springai \
  --container-name app --image ghcr.io/<github-owner>/tickettriage-springai:sha-<full commit SHA>
```

This starts a new replica with an empty database, which the older image sets up itself, so there
are no migrations to undo. Save any data you need first.

`v1.0.0` has no `/live`. With the current Terraform applied, the liveness probe would keep
restarting it, so don't roll back that far.

## Changing keys

A running app keeps its old secrets until it is restarted. After any change below:

```sh
az containerapp revision list --name ca-tickettriage-springai --resource-group rg-tickettriage-springai \
  --query "[].name" --output tsv
az containerapp revision restart --name ca-tickettriage-springai --resource-group rg-tickettriage-springai \
  --revision <name>
```

A restart also empties the database.

| Key | How |
|---|---|
| Intake key | Run `terraform -chdir=infra apply -replace=random_password.intake_api_key`, then restart. Read the new key with `terraform -chdir=infra output -raw intake_api_key`. |
| Agent key | Run `terraform -chdir=infra apply -replace=random_password.agent_api_key`, then restart. Read the new key with `terraform -chdir=infra output -raw agent_api_key`. |
| Azure OpenAI | Regenerate the key on the Azure OpenAI resource, set `azure_openai_api_key` in `terraform.tfvars`, apply, restart. |
| Database passwords | `terraform -chdir=infra apply -replace=random_password.db`, then restart: the new, empty database is created with the new password. |

GitHub signs in to Azure without a stored password, so there is no deployment key to change.

## Limits to know

- **The database is temporary.** Postgres runs beside the app, and its data is lost at every
  restart, release and idle spell. Move to Azure Database for PostgreSQL before keeping data that
  matters: it also brings automatic backups, which this setup doesn't have.
- **One replica.** A second one would have its own, separate database. How much load one replica
  takes has not been tested.
- **The intake limit is per replica** and kept in memory, so it starts again at each restart.
