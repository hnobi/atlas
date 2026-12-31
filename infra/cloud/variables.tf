variable "project" {
  description = "ID of an existing, empty project with billing. Atlas gets it for itself."
  type        = string
}

variable "region" {
  type    = string
  default = "europe-west2"
}

variable "alert_email" {
  description = "Who is told about errors, long running times and cost."
  type        = string
}

variable "billing_account" {
  description = "ID of the billing account, for the budget."
  type        = string
}

variable "budget" {
  description = "Monthly amount in the currency of the billing account. A warning, not a limit."
  type        = number
  default     = 25
}

variable "image" {
  description = "The first release, by digest. Empty until it has been pushed. Later ones come from infra/deploy.sh."
  type        = string
  default     = null
  validation {
    condition     = var.image == null || can(regex("@sha256:[0-9a-f]{64}$", var.image))
    error_message = "Give the image by digest (…@sha256:…), so that what runs is what was scanned."
  }
}

variable "github_repository" {
  description = "Number of the GitHub repository whose main branch may deploy. Without it, only people can."
  type        = string
  default     = null
  validation {
    condition     = var.github_repository == null || can(regex("^[0-9]+$", var.github_repository))
    error_message = "Give the number of the repository and not its name, which somebody else could take later."
  }
}

variable "sign_in_client" {
  description = "ID of the Google sign-in client. Its secret goes into Secret Manager by hand."
  type        = string
  default     = null
  validation {
    condition     = var.image == null || var.sign_in_client != null
    error_message = "The service needs the ID of the sign-in client."
  }
}
