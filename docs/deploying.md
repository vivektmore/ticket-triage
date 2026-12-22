# Deploying to Azure

The infrastructure is Terraform in `infra/`; releases go out with the **Deploy** workflow
(`.github/workflows/deploy.yml`). This page lists the owner's steps in order. Every value
below is a placeholder: keep real ones in `infra/terraform.tfvars`, Terraform state and
GitHub secrets, none of which is committed.

## What it creates

One resource group, `rg-tickettriage-springai`, tagged `project=tickettriage-springai`, `env=prod`,
`owner=vivek`:

| Resource | Purpose |
|---|---|
| Log Analytics workspace `law-tickettriage-springai` | Container logs, kept 30 days, ingestion capped at 0.5 GB a day. |
| Log alert and action group | An email when a ticket falls back to the keyword rules or the app logs an error. |
| Container Apps environment `cae-tickettriage-springai` | Consumption plan that hosts the app. |
| Container app `ca-tickettriage-springai` | 0 to 1 replicas, public HTTPS ingress. Two containers per replica: `app` (the service) and `postgres` (Postgres 16 on local EmptyDir storage). |
| Entra app registration `sp-tickettriage-springai-deploy` | Identity the Deploy workflow signs in with: a federated credential for the GitHub environment `production` (no client secret) and Contributor on the resource group only. |

Terraform also generates the database password and both API keys (`INTAKE_API_KEY`,
`AGENT_API_KEY`). It does **not** create an Azure OpenAI resource: bring an existing one,
or set `llm_provider = "fake"` to run on the offline keyword rules.

## What costs money

- **Container Apps:** billed per second only while a replica runs; it scales to zero after
  a few idle minutes. Light use usually stays inside Azure's monthly free allowance.
- **Azure OpenAI:** per token, on your own resource (nothing with `llm_provider = "fake"`).
- **Failure alert:** a monthly charge for a log rule that runs every 15 minutes.
- **Log Analytics:** per GB ingested, capped at 0.5 GB a day.
- GHCR images of a public repository are free.

Prices change; check the Azure pricing pages, set a budget alert on `rg-tickettriage-springai`
before the first apply, and run `terraform destroy` when the deployment is idle.

## The database resets when the app is idle

Postgres runs beside the app in the same replica and keeps its files on EmptyDir storage,
so the data lives only as long as the replica. Every new replica starts with an empty
database: after the app scales to zero, after each Deploy run or `terraform apply` that
changes the app, and whenever Azure moves the replica. Flyway then creates the empty schema
again. This keeps the idle cost near zero and suits short sessions.

For data that must survive, use Azure Database for PostgreSQL instead. That is a change to
`infra/main.tf`, not a setting: point `DB_URL` and `DB_USER` at the server, remove the
`postgres` container and the `pgdata` volume, and lift the one-replica limit.

For the same reason the app never runs more than one replica: a second one would have its
own, separate database.

## Owner steps

Prerequisites: the Azure CLI (`az login` done), Terraform 1.7 or newer, permission to
create app registrations in the tenant, and Owner, User Access Administrator or Role Based
Access Control Administrator on the subscription (the apply grants the deploy identity a
role on the resource group, which Contributor alone cannot do).

### 1. Publish the first image

Terraform needs an image to start the app with. In GitHub, run the **Deploy** workflow by
hand with **deploy** unticked: it pushes `ghcr.io/<github-owner>/tickettriage-springai:sha-<commit>`
and skips the Azure steps. The option appears once this workflow is on the default branch,
because manual runs use the default branch's copy. Then, in the package's settings on
GitHub, set its visibility to public: the container app pulls it without registry
credentials.

### 2. Apply the infrastructure

```sh
cp infra/terraform.tfvars.example infra/terraform.tfvars   # fill it in; it is git-ignored
terraform -chdir=infra init
terraform -chdir=infra plan -out=main.tfplan
terraform -chdir=infra apply main.tfplan
```

This creates billable resources. State stays in `infra/` on your machine (git-ignored) and
holds secrets (the database password, both API keys, the Azure OpenAI key), so keep it
private and backed up.

The first request after the apply waits for both containers to start; the app's startup
probe allows up to three minutes, and Flyway retries until Postgres accepts connections.

### 3. Let the Deploy workflow sign in

Read the three IDs from Terraform:

```sh
terraform -chdir=infra output azure_client_id
terraform -chdir=infra output azure_tenant_id
terraform -chdir=infra output azure_subscription_id
```

In the repository's **Settings > Environments**, open (or create) `production` and add them
as the secrets `AZURE_CLIENT_ID`, `AZURE_TENANT_ID` and `AZURE_SUBSCRIPTION_ID`. Limit the
environment's deployment branches and tags to `v*` tags and `main`, and add yourself as a
required reviewer, so every deployment waits for your approval. Image-only runs of Deploy
use the same environment, so from now on they wait for your approval too.

If the Azure sign-in fails with a subject mismatch, the repository's OIDC subject uses
immutable IDs: set `github_repo` to the `owner@<owner-id>/tickettriage-springai@<repo-id>` form shown
in the error and apply again.

### 4. Release

```sh
git tag v1.0.0 && git push origin v1.0.0
```

The workflow pushes the image (tagged with the version and the commit SHA), points the `app`
container at it and checks `GET /health`. A later `terraform apply` does not roll the image
back: Terraform ignores the `app` image after the first apply.

### 5. Use it

```sh
terraform -chdir=infra output container_app_url
terraform -chdir=infra output -raw intake_api_key
terraform -chdir=infra output -raw agent_api_key
```

Open the URL for the Agent Queue UI and paste the two keys into its key bar (they stay in
the browser session only). Swagger UI is at `/swagger-ui.html`. Don't paste the keys into
shared documents or screenshots.

## Removing it

```sh
terraform -chdir=infra destroy
```

This deletes the resource group with everything in it, the app registration and its role
assignment. An Azure OpenAI resource you brought yourself is not touched; delete it
separately if you made it only for this service. Until you apply again, a pushed tag's
deployment fails at the Azure sign-in. Recreating everything later is steps 2 and 3 again;
the app registration gets a new client ID, so update `AZURE_CLIENT_ID` in step 3.
