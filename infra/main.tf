terraform {
  required_version = ">= 1.7.0"
  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 4.0"
    }
    azuread = {
      source  = "hashicorp/azuread"
      version = "~> 3.0"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.0"
    }
  }
}

provider "azurerm" {
  subscription_id = var.subscription_id
  features {}
}

provider "azuread" {}

data "azuread_client_config" "current" {}

locals {
  tags = {
    project = "tickettriage-springai"
    env     = "prod"
    owner   = "vivek"
  }

  # The database runs beside the app in the same replica, so it is reached on localhost.
  db_name = "ticket_triage"
  db_user = "triage_app"
  db_url  = "jdbc:postgresql://localhost:5432/${local.db_name}"

  spring_ai_chat_model = var.llm_provider == "azure-openai" ? "openai" : "none"
}

resource "azurerm_resource_group" "this" {
  name     = "rg-tickettriage-springai"
  location = var.location
  tags     = local.tags
}

resource "azurerm_log_analytics_workspace" "this" {
  name                = "law-tickettriage-springai"
  location            = azurerm_resource_group.this.location
  resource_group_name = azurerm_resource_group.this.name
  sku                 = "PerGB2018"
  retention_in_days   = 30
  daily_quota_gb      = 0.5
  tags                = local.tags
}

resource "azurerm_container_app_environment" "this" {
  name                       = "cae-tickettriage-springai"
  location                   = azurerm_resource_group.this.location
  resource_group_name        = azurerm_resource_group.this.name
  log_analytics_workspace_id = azurerm_log_analytics_workspace.this.id
  tags                       = local.tags

  workload_profile {
    name                  = "Consumption"
    workload_profile_type = "Consumption"
  }
}

resource "random_password" "db" {
  length  = 32
  special = false
}

resource "random_password" "intake_api_key" {
  length  = 40
  special = false
}

resource "random_password" "agent_api_key" {
  length  = 40
  special = false
}

# One replica holds both containers. Postgres keeps its files on EmptyDir, so the
# database is cleared whenever the app scales to zero; Flyway recreates the schema on
# the next start. Use Azure Database for PostgreSQL if tickets must be kept.
resource "azurerm_container_app" "this" {
  name                         = "ca-tickettriage-springai"
  container_app_environment_id = azurerm_container_app_environment.this.id
  resource_group_name          = azurerm_resource_group.this.name
  revision_mode                = "Single"
  workload_profile_name        = "Consumption"
  tags                         = local.tags

  secret {
    name  = "db-password"
    value = random_password.db.result
  }

  secret {
    name  = "intake-api-key"
    value = random_password.intake_api_key.result
  }

  secret {
    name  = "agent-api-key"
    value = random_password.agent_api_key.result
  }

  secret {
    name  = "azure-openai-api-key"
    value = var.azure_openai_api_key
  }

  ingress {
    external_enabled = true
    target_port      = 8080
    transport        = "auto"

    traffic_weight {
      percentage      = 100
      latest_revision = true
    }
  }

  template {
    min_replicas = 0
    # Each replica has its own database, so more than one would split the tickets.
    max_replicas = 1

    volume {
      name         = "pgdata"
      storage_type = "EmptyDir"
    }

    container {
      name   = "postgres"
      image  = "postgres:16.6-alpine"
      cpu    = 0.25
      memory = "0.5Gi"

      env {
        name  = "POSTGRES_DB"
        value = local.db_name
      }
      env {
        name  = "POSTGRES_USER"
        value = local.db_user
      }
      env {
        name        = "POSTGRES_PASSWORD"
        secret_name = "db-password"
      }
      env {
        name  = "PGDATA"
        value = "/var/lib/postgresql/data/pgdata"
      }

      volume_mounts {
        name = "pgdata"
        path = "/var/lib/postgresql/data"
      }

      # Explicit probes so Azure never applies its default ingress-port probe to this sidecar.
      startup_probe {
        transport               = "TCP"
        port                    = 5432
        interval_seconds        = 5
        failure_count_threshold = 12
      }

      liveness_probe {
        transport = "TCP"
        port      = 5432
      }
    }

    container {
      name   = "app"
      image  = var.image
      cpu    = 0.5
      memory = "1Gi"

      env {
        name  = "APP_ENV"
        value = "production"
      }
      env {
        name  = "AUTOMATION_PAUSED"
        value = tostring(var.automation_paused)
      }
      env {
        name  = "DB_URL"
        value = local.db_url
      }
      env {
        name  = "DB_USER"
        value = local.db_user
      }
      env {
        name        = "DB_PASSWORD"
        secret_name = "db-password"
      }
      env {
        # Postgres starts alongside the app, so Flyway retries until it accepts connections.
        name  = "SPRING_FLYWAY_CONNECT_RETRIES"
        value = "10"
      }
      env {
        name        = "INTAKE_API_KEY"
        secret_name = "intake-api-key"
      }
      env {
        name        = "AGENT_API_KEY"
        secret_name = "agent-api-key"
      }
      env {
        name  = "TRIAGE_LLM_PROVIDER"
        value = var.llm_provider
      }
      env {
        name  = "SPRING_AI_CHAT_MODEL"
        value = local.spring_ai_chat_model
      }
      env {
        name  = "AZURE_OPENAI_ENDPOINT"
        value = var.azure_openai_endpoint == "" ? "https://placeholder.openai.azure.com/" : var.azure_openai_endpoint
      }
      env {
        name        = "AZURE_OPENAI_API_KEY"
        secret_name = "azure-openai-api-key"
      }
      env {
        name  = "AZURE_OPENAI_DEPLOYMENT"
        value = var.azure_openai_deployment
      }
      env {
        name  = "AZURE_OPENAI_TEMPERATURE"
        value = var.azure_openai_temperature
      }
      env {
        name  = "TRIAGE_INPUT_COST_PER_1K_USD"
        value = var.input_cost_per_1k_usd
      }
      env {
        name  = "TRIAGE_OUTPUT_COST_PER_1K_USD"
        value = var.output_cost_per_1k_usd
      }

      startup_probe {
        transport               = "HTTP"
        port                    = 8080
        path                    = "/health"
        initial_delay           = 10
        interval_seconds        = 10
        failure_count_threshold = 18
      }

      # Not /health, which also checks the database: a failed liveness probe restarts the app,
      # and that would not bring the database back.
      liveness_probe {
        transport = "HTTP"
        port      = 8080
        path      = "/live"
        timeout   = 5
      }
    }

    http_scale_rule {
      name                = "http-concurrency"
      concurrent_requests = "20"
    }
  }

  lifecycle {
    # The deploy workflow rolls out new images; a later apply must not roll them back.
    ignore_changes = [template[0].container[1].image]

    # Fail at plan time instead of starting an app that refuses its settings.
    precondition {
      condition     = var.llm_provider != "azure-openai" || length(trimspace(var.azure_openai_endpoint)) > 0
      error_message = "azure_openai_endpoint is required when llm_provider = \"azure-openai\"."
    }

    precondition {
      condition     = var.llm_provider != "azure-openai" || !contains(["", "not-configured"], trimspace(var.azure_openai_api_key))
      error_message = "azure_openai_api_key is required when llm_provider = \"azure-openai\"."
    }
  }
}

# Identity the deploy workflow signs in with (OIDC federated credential, no client secret).
resource "azuread_application" "deploy" {
  display_name = "sp-tickettriage-springai-deploy"
  owners       = [data.azuread_client_config.current.object_id]
  tags         = [for k, v in local.tags : "${k}:${v}"]
}

resource "azuread_service_principal" "deploy" {
  client_id = azuread_application.deploy.client_id
  owners    = [data.azuread_client_config.current.object_id]
  tags      = [for k, v in local.tags : "${k}:${v}"]
}

resource "azuread_application_federated_identity_credential" "github" {
  application_id = azuread_application.deploy.id
  display_name   = "github-production"
  description    = "Deploy workflow, GitHub environment production"
  audiences      = ["api://AzureADTokenExchange"]
  issuer         = "https://token.actions.githubusercontent.com"
  subject        = "repo:${var.github_repo}:environment:production"
}

resource "azurerm_role_assignment" "deploy" {
  scope                = azurerm_resource_group.this.id
  role_definition_name = "Contributor"
  principal_id         = azuread_service_principal.deploy.object_id

  skip_service_principal_aad_check = true
}

# Failure alert: an email when the app logs a failure.
resource "azurerm_monitor_action_group" "owner" {
  name                = "ag-tickettriage-springai"
  resource_group_name = azurerm_resource_group.this.name
  short_name          = "tickettriage"
  tags                = local.tags

  dynamic "email_receiver" {
    for_each = var.budget_contact_emails
    content {
      name                    = "owner-${email_receiver.key}"
      email_address           = email_receiver.value
      use_common_alert_schema = true
    }
  }
}

resource "azurerm_monitor_scheduled_query_rules_alert_v2" "failures" {
  name                = "alert-tickettriage-springai-failures"
  display_name        = "tickettriage-springai: the app logged a failure"
  description         = "What to do: docs/operations.md, When something is wrong."
  location            = azurerm_resource_group.this.location
  resource_group_name = azurerm_resource_group.this.name
  scopes              = [azurerm_log_analytics_workspace.this.id]
  severity            = 1
  tags                = local.tags

  # The window is longer than the interval, so a line that arrives late is still counted.
  evaluation_frequency = "PT15M"
  window_duration      = "PT30M"

  # One email when failures start and one when they stop, not one per check.
  auto_mitigation_enabled = true

  # The log table exists only once a container has written to it, so on the first apply Azure
  # would refuse the query.
  skip_query_validation = true

  criteria {
    # A ticket sorted by the keyword rules means the model failed, which is logged as INFO.
    # Tests check these texts against the app's real log lines.
    query                   = <<-KQL
      ContainerAppConsoleLogs_CL
      | where ContainerAppName_s == "ca-tickettriage-springai"
      | where Log_s contains '"level":"ERROR"'
          or Log_s contains 'fallback=true'
    KQL
    time_aggregation_method = "Count"
    operator                = "GreaterThan"
    threshold               = 0
  }

  action {
    action_groups = [azurerm_monitor_action_group.owner.id]
  }
}

# Budget alerts on this project's resource group, set before the first deploy.
resource "azurerm_consumption_budget_resource_group" "monthly" {
  name              = "budget-${azurerm_resource_group.this.name}"
  resource_group_id = azurerm_resource_group.this.id
  amount            = var.monthly_budget_amount
  time_grain        = "Monthly"

  time_period {
    start_date = formatdate("YYYY-MM-01'T'00:00:00Z", timestamp())
  }

  notification {
    enabled        = true
    operator       = "GreaterThanOrEqualTo"
    threshold      = 50
    threshold_type = "Actual"
    contact_emails = var.budget_contact_emails
  }

  notification {
    enabled        = true
    operator       = "GreaterThanOrEqualTo"
    threshold      = 100
    threshold_type = "Actual"
    contact_emails = var.budget_contact_emails
  }

  lifecycle {
    ignore_changes = [time_period]
  }
}
