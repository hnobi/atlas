output "address" { value = local.address }
output "sign_in_return_address" { value = "${local.address}/login/oauth2/code/atlas" }
output "registry" { value = "${var.region}-docker.pkg.dev/${var.project}/${google_artifact_registry_repository.atlas.repository_id}/atlas" }
output "github_provider" { value = one(google_iam_workload_identity_pool_provider.checks[*].name) }
