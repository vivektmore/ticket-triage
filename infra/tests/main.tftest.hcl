# Plan-only checks with mocked providers: no Azure sign-in, nothing is created.
mock_provider "azurerm" {
  mock_resource "azurerm_log_analytics_workspace" {
    defaults = {
      id = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-tickettriage-springai/providers/Microsoft.OperationalInsights/workspaces/law-tickettriage-springai"
    }
  }
  mock_resource "azurerm_resource_group" {
    defaults = {
      id = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-tickettriage-springai"
    }
  }
}

mock_provider "azuread" {
  mock_data "azuread_client_config" {
    defaults = {
      object_id = "11111111-1111-1111-1111-111111111111"
      tenant_id = "22222222-2222-2222-2222-222222222222"
    }
  }
  mock_resource "azuread_application" {
    defaults = {
      id        = "/applications/33333333-3333-3333-3333-333333333333"
      client_id = "44444444-4444-4444-4444-444444444444"
    }
  }
  mock_resource "azuread_service_principal" {
    defaults = {
      object_id = "55555555-5555-5555-5555-555555555555"
    }
  }
}
mock_provider "random" {}

variables {
  subscription_id       = "00000000-0000-0000-0000-000000000000"
  image                 = "ghcr.io/example/tickettriage-springai:sha-test"
  azure_openai_endpoint = "https://example.openai.azure.com/"
  azure_openai_api_key  = "test-key"
  monthly_budget_amount = 40
  budget_contact_emails = ["alerts@example.com"]
}

run "app_runs_in_production_mode_with_a_budget" {
  command = plan

  assert {
    condition     = one([for e in azurerm_container_app.this.template[0].container[1].env : e.value if e.name == "APP_ENV"]) == "production"
    error_message = "The app container must set APP_ENV=production so sample keys are refused."
  }

  assert {
    condition     = length(azurerm_consumption_budget_resource_group.monthly.notification) == 2
    error_message = "The resource group budget must alert at two thresholds."
  }
}

run "a_database_outage_does_not_restart_the_app" {
  command = plan

  assert {
    condition     = azurerm_container_app.this.template[0].container[1].startup_probe[0].path == "/health" && azurerm_container_app.this.template[0].container[1].liveness_probe[0].path == "/live"
    error_message = "Startup checks the database through /health; liveness must use /live, which does not."
  }
}

run "the_failure_alert_watches_the_app_and_emails_the_budget_contacts" {
  command = plan

  assert {
    condition     = strcontains(azurerm_monitor_scheduled_query_rules_alert_v2.failures.criteria[0].query, azurerm_container_app.this.name)
    error_message = "The alert's query must name the container app."
  }

  assert {
    condition     = one(azurerm_monitor_action_group.owner.email_receiver).email_address == "alerts@example.com"
    error_message = "Failure alerts must go to budget_contact_emails."
  }
}

run "azure_openai_wires_the_openai_client" {
  command = plan

  assert {
    condition     = one([for e in azurerm_container_app.this.template[0].container[1].env : e.value if e.name == "SPRING_AI_CHAT_MODEL"]) == "openai"
    error_message = "azure-openai must set SPRING_AI_CHAT_MODEL=openai."
  }

  assert {
    condition     = azurerm_container_app.this.template[0].min_replicas == 0 && azurerm_container_app.this.template[0].max_replicas == 1
    error_message = "The app must scale to zero and never run a second replica with its own database."
  }

  assert {
    condition     = one([for e in azurerm_container_app.this.template[0].container[1].env : e.value if e.name == "DB_URL"]) == "jdbc:postgresql://localhost:5432/ticket_triage"
    error_message = "The app must reach the Postgres sidecar on localhost."
  }

  assert {
    condition     = azurerm_container_app.this.template[0].container[1].name == "app" && azurerm_container_app.this.template[0].container[0].name == "postgres"
    error_message = "The deploy workflow updates the container named app; the image ignore rule points at container[1]."
  }

  assert {
    condition     = azuread_application_federated_identity_credential.github.subject == "repo:vivektmore/tickettriage-springai:environment:production"
    error_message = "The OIDC subject must match the deploy job's production environment."
  }
}

run "fake_provider_needs_no_openai_settings" {
  command = plan

  variables {
    llm_provider          = "fake"
    azure_openai_endpoint = ""
    azure_openai_api_key  = "not-configured"
  }

  assert {
    condition     = one([for e in azurerm_container_app.this.template[0].container[1].env : e.value if e.name == "SPRING_AI_CHAT_MODEL"]) == "none"
    error_message = "fake must set SPRING_AI_CHAT_MODEL=none."
  }
}

run "azure_openai_without_endpoint_is_refused" {
  command = plan

  variables {
    azure_openai_endpoint = ""
  }

  expect_failures = [azurerm_container_app.this]
}

run "azure_openai_without_key_is_refused" {
  command = plan

  variables {
    azure_openai_api_key = "not-configured"
  }

  expect_failures = [azurerm_container_app.this]
}

run "unknown_provider_is_refused" {
  command = plan

  variables {
    llm_provider = "ollama"
  }

  expect_failures = [var.llm_provider]
}
