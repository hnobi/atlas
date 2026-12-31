terraform {
  required_version = "~> 1.11"
  required_providers {
    google = { source = "hashicorp/google", version = "~> 8.12" }
    random = { source = "hashicorp/random", version = "~> 3.9" }
  }
  # Which bucket is said when it is set up, because it belongs to whoever runs this. See docs/07-hosting.md.
  backend "gcs" {}
}

provider "google" {
  project = var.project
  region  = var.region
  # The budget belongs to the billing account, so Google has to be told which project asks.
  billing_project       = var.project
  user_project_override = true
}
