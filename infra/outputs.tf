output "container_app_url" {
  value       = "https://${azurerm_container_app.this.ingress[0].fqdn}"
  description = "Public HTTPS URL of the service."
}

output "intake_api_key" {
  value       = random_password.intake_api_key.result
  sensitive   = true
  description = "Key for POST /api/v1/tickets. Read with: terraform output -raw intake_api_key"
}

output "agent_api_key" {
  value       = random_password.agent_api_key.result
  sensitive   = true
  description = "Key for the Agent Queue UI and review endpoints. Read with: terraform output -raw agent_api_key"
}

output "azure_client_id" {
  value       = azuread_application.deploy.client_id
  description = "GitHub secret AZURE_CLIENT_ID for the deploy workflow."
}

output "azure_tenant_id" {
  value       = data.azuread_client_config.current.tenant_id
  description = "GitHub secret AZURE_TENANT_ID for the deploy workflow."
}

output "azure_subscription_id" {
  value       = var.subscription_id
  description = "GitHub secret AZURE_SUBSCRIPTION_ID for the deploy workflow."
}
