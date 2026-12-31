# Lets the checks of one GitHub repository put a release online, without any key. Left out unless its number is given.
locals {
  deploys = var.github_repository == null ? 0 : 1
}

resource "google_iam_workload_identity_pool" "github" {
  count                     = local.deploys
  workload_identity_pool_id = "github"
  depends_on                = [google_project_service.used]
}

resource "google_iam_workload_identity_pool_provider" "checks" {
  count                              = local.deploys
  workload_identity_pool_id          = google_iam_workload_identity_pool.github[0].workload_identity_pool_id
  workload_identity_pool_provider_id = "checks"
  attribute_mapping = {
    "google.subject"          = "assertion.sub"
    "attribute.repository_id" = "assertion.repository_id"
  }
  # The number, because a name can be given up and taken by somebody else.
  attribute_condition = join(" && ", [
    "assertion.repository_id == '${var.github_repository}'",
    "assertion.ref == 'refs/heads/main'",
    "assertion.workflow_ref.endsWith('/.github/workflows/checks.yml@refs/heads/main')",
  ])
  oidc { issuer_uri = "https://token.actions.githubusercontent.com" }
}

resource "google_service_account" "deploy" {
  count       = local.deploys
  account_id  = "atlas-deploy"
  description = "Puts releases online"
  depends_on  = [google_project_service.used]
}

resource "google_service_account_iam_member" "github" {
  count              = local.deploys
  service_account_id = google_service_account.deploy[0].name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.github[0].name}/attribute.repository_id/${var.github_repository}"
}

# It can start any image as the server and as the owner, so whoever may change main can reach the data.
resource "google_service_account_iam_member" "deploy" {
  for_each           = { for name, account in google_service_account.atlas : name => account.name if local.deploys == 1 }
  service_account_id = each.value
  role               = "roles/iam.serviceAccountUser"
  member             = google_service_account.deploy[0].member
}

resource "google_artifact_registry_repository_iam_member" "deploy" {
  count      = local.deploys
  repository = google_artifact_registry_repository.atlas.name
  location   = var.region
  role       = "roles/artifactregistry.writer"
  member     = google_service_account.deploy[0].member
}

resource "google_project_iam_custom_role" "backup" {
  count       = local.deploys
  role_id     = "atlasBackup"
  title       = "Back up the database of Atlas"
  description = "Can neither restore nor delete a backup"
  permissions = ["cloudsql.backupRuns.create", "cloudsql.backupRuns.get", "cloudsql.instances.get"]
  depends_on  = [google_project_service.used]
}

# For the whole project, which holds nothing but Atlas.
resource "google_project_iam_member" "deploy" {
  for_each = local.deploys == 0 ? {} : { run = "roles/run.developer", backup = google_project_iam_custom_role.backup[0].name }
  project  = var.project
  role     = each.value
  member   = google_service_account.deploy[0].member
}
