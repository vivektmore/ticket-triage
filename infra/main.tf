terraform {
  required_version = ">= 1.7.0"
  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 4.0"
    }
  }
}

provider "azurerm" {
  features {}
}

locals {
  tags = {
    project = "ticket-triage"
    env     = "prod"
    owner   = "vivek"
  }
}

resource "azurerm_resource_group" "this" {
  name     = "rg-ticket-triage"
  location = var.location
  tags     = local.tags
}

resource "azurerm_log_analytics_workspace" "this" {
  name                = "law-ticket-triage"
  location            = azurerm_resource_group.this.location
  resource_group_name = azurerm_resource_group.this.name
  sku                 = "PerGB2018"
  retention_in_days   = 30
  tags                = local.tags
}

resource "azurerm_container_app_environment" "this" {
  name                       = "cae-ticket-triage"
  location                   = azurerm_resource_group.this.location
  resource_group_name        = azurerm_resource_group.this.name
  log_analytics_workspace_id = azurerm_log_analytics_workspace.this.id
  tags                       = local.tags
}

resource "azurerm_container_app" "this" {
  name                         = "ca-ticket-triage"
  container_app_environment_id = azurerm_container_app_environment.this.id
  resource_group_name          = azurerm_resource_group.this.name
  revision_mode                = "Single"
  tags                         = local.tags

  secret {
    name  = "db-password"
    value = var.db_password
  }

  secret {
    name  = "intake-api-key"
    value = var.intake_api_key
  }

  secret {
    name  = "agent-api-key"
    value = var.agent_api_key
  }

  secret {
    name  = "azure-openai-api-key"
    value = var.azure_openai_api_key
  }

  template {
    min_replicas = 0
    max_replicas = 2

    container {
      name   = "ticket-triage"
      image  = "ghcr.io/vivektmore/ticket-triage:${var.image_tag}"
      cpu    = 0.5
      memory = "1Gi"

      env {
        name  = "DB_URL"
        value = var.db_url
      }
      env {
        name  = "DB_USER"
        value = var.db_user
      }
      env {
        name        = "DB_PASSWORD"
        secret_name = "db-password"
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
        value = "azure-openai"
      }
      env {
        name  = "SPRING_AI_CHAT_MODEL"
        value = "azure-openai"
      }
      env {
        name  = "AZURE_OPENAI_ENDPOINT"
        value = var.azure_openai_endpoint
      }
      env {
        name        = "AZURE_OPENAI_API_KEY"
        secret_name = "azure-openai-api-key"
      }
      env {
        name  = "AZURE_OPENAI_DEPLOYMENT"
        value = var.azure_openai_deployment
      }
    }
  }

  ingress {
    external_enabled = true
    target_port      = 8080
    traffic_weight {
      percentage      = 100
      latest_revision = true
    }
  }
}
