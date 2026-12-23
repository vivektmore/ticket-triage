variable "subscription_id" {
  type        = string
  description = "Azure subscription to deploy to. Pass it on the command line or in an untracked tfvars file, never in the repository."
}

variable "location" {
  type        = string
  default     = "eastus2"
  description = "Azure region for every resource."
}

variable "image" {
  type        = string
  description = "Container image for the first apply, e.g. ghcr.io/<owner>/tickettriage-springai:sha-<commit>. Later images are rolled out by the deploy workflow."
}

variable "llm_provider" {
  type        = string
  default     = "azure-openai"
  description = "Triage model: azure-openai, or fake for the offline keyword classifier (no model costs)."

  validation {
    condition     = contains(["azure-openai", "fake"], var.llm_provider)
    error_message = "llm_provider must be \"azure-openai\" or \"fake\"."
  }
}

variable "azure_openai_endpoint" {
  type        = string
  default     = ""
  description = "Azure OpenAI endpoint URL, e.g. https://<resource>.openai.azure.com/ (required with azure-openai)."
}

variable "azure_openai_api_key" {
  type        = string
  sensitive   = true
  default     = "not-configured"
  description = "Azure OpenAI API key (required with azure-openai)."
}

variable "azure_openai_deployment" {
  type        = string
  default     = "gpt-4o-mini"
  description = "Azure OpenAI chat deployment name."
}

variable "azure_openai_temperature" {
  type        = string
  default     = "1.0"
  description = "Sampling temperature; some newer deployments accept only 1.0."
}

variable "input_cost_per_1k_usd" {
  type        = string
  default     = "0.00015"
  description = "Input token price per 1K tokens, used for the cost column in the audit log. Set it to your deployment's price."
}

variable "output_cost_per_1k_usd" {
  type        = string
  default     = "0.00060"
  description = "Output token price per 1K tokens, used for the cost column in the audit log. Set it to your deployment's price."
}

variable "github_repo" {
  type        = string
  default     = "vivektmore/tickettriage-springai"
  description = "Repository allowed to deploy, as it appears in GitHub's OIDC subject claim (owner/repo, or the owner@id/repo@id form if the repository uses immutable IDs in its subject)."
}

variable "monthly_budget_amount" {
  description = "Monthly budget for this resource group, in the subscription's billing currency (USD, EUR, INR, ...); alerts fire at 50% and 100%. No default, because the same number means a different amount in each currency."
  type        = number
}

variable "budget_contact_emails" {
  description = "Email addresses that receive budget and failure alerts (set in terraform.tfvars, not committed)."
  type        = list(string)

  validation {
    condition     = length(var.budget_contact_emails) > 0
    error_message = "Provide at least one budget alert email."
  }
}

variable "automation_paused" {
  description = "Kill switch: true pauses automated actions (see docs/operations.md)."
  type        = bool
  default     = false
}
