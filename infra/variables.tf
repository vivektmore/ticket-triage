variable "location" {
  type    = string
  default = "eastus2"
}

variable "image_tag" {
  type        = string
  description = "GHCR image tag (git SHA or semver tag)"
}

variable "db_url" {
  type      = string
  sensitive = true
}

variable "db_user" {
  type = string
}

variable "db_password" {
  type      = string
  sensitive = true
}

variable "intake_api_key" {
  type      = string
  sensitive = true
}

variable "agent_api_key" {
  type      = string
  sensitive = true
}

variable "azure_openai_endpoint" {
  type = string
}

variable "azure_openai_api_key" {
  type      = string
  sensitive = true
}

variable "azure_openai_deployment" {
  type    = string
  default = "gpt-4o-mini"
}
