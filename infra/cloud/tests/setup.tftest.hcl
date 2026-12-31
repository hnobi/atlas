# Checks what would be created, without a Google account: terraform -chdir=infra/cloud test
mock_provider "google" {
  mock_data "google_project" {
    defaults = { number = "123456789" }
  }
  mock_resource "google_compute_network" {
    defaults = { id = "projects/atlas-example/global/networks/atlas" }
  }
  mock_resource "google_sql_database_instance" {
    defaults = {
      private_ip_address = "10.20.0.3"
      server_ca_cert     = [{ cert = "certificate" }]
    }
  }
}
mock_provider "random" {}
override_resource {
  target = google_service_account.atlas["server"]
  values = { name = "projects/atlas-example/serviceAccounts/server@example.com", email = "server@example.com", member = "serviceAccount:server@example.com" }
}
override_resource {
  target = google_service_account.atlas["owner"]
  values = { name = "projects/atlas-example/serviceAccounts/owner@example.com", email = "owner@example.com", member = "serviceAccount:owner@example.com" }
}
override_resource {
  target = google_service_account.deploy
  values = { name = "projects/atlas-example/serviceAccounts/deploy@example.com", member = "serviceAccount:deploy@example.com" }
}
override_resource {
  target = google_iam_workload_identity_pool.github
  values = { name = "projects/123456789/locations/global/workloadIdentityPools/github" }
}
override_resource {
  target = google_project_iam_custom_role.backup
  values = { name = "projects/atlas-example/roles/atlasBackup" }
}

variables {
  project         = "atlas-example"
  alert_email     = "someone@example.com"
  billing_account = "000000-000000-000000"
}

run "before_the_first_image" {
  command = plan
  assert {
    condition     = length(google_cloud_run_v2_service.atlas) == 0 && length(google_cloud_run_v2_job.atlas) == 0
    error_message = "Nothing can run without an image"
  }
}

run "an_image_needs_its_digest" {
  command = plan
  variables {
    image          = "europe-west2-docker.pkg.dev/atlas-example/atlas/atlas:latest"
    sign_in_client = "client"
  }
  expect_failures = [var.image]
}

run "a_repository_is_a_number" {
  command = plan
  variables { github_repository = "someone/atlas" }
  expect_failures = [var.github_repository]
}

run "a_service_needs_a_sign_in_client" {
  command = plan
  variables { image = "atlas@sha256:0000000000000000000000000000000000000000000000000000000000000000" }
  expect_failures = [var.sign_in_client]
}

run "the_test_environment" {
  command = apply
  variables {
    image          = "atlas@sha256:0000000000000000000000000000000000000000000000000000000000000000"
    sign_in_client = "client"
  }

  # Cost
  assert {
    condition = (google_cloud_run_v2_service.atlas[0].template[0].scaling[0].min_instance_count == 0
    && google_cloud_run_v2_service.atlas[0].template[0].scaling[0].max_instance_count == 1)
    error_message = "The service must be able to stop, and there may never be two"
  }
  assert {
    condition = (google_sql_database_instance.atlas.settings[0].tier == "db-f1-micro"
      && google_sql_database_instance.atlas.settings[0].edition == "ENTERPRISE"
    && google_sql_database_instance.atlas.settings[0].availability_type == "ZONAL")
    error_message = "This is not the small database that the cost was worked out for"
  }

  # The database is private, encrypted and hard to delete
  assert {
    condition = (google_sql_database_instance.atlas.settings[0].ip_configuration[0].ipv4_enabled == false
      && google_sql_database_instance.atlas.settings[0].ip_configuration[0].ssl_mode == "ENCRYPTED_ONLY"
    && strcontains(local.database.ATLAS_DB_URL, "10.20.0.3:5432/atlas?sslmode=verify-ca&"))
    error_message = "The database must have no public address, and its certificate must be checked"
  }
  assert {
    condition     = google_sql_database_instance.atlas.deletion_protection && google_sql_database_instance.atlas.settings[0].deletion_protection_enabled
    error_message = "The database must be protected against deletion"
  }

  # The server is not the owner
  assert {
    condition     = google_cloud_run_v2_service.atlas[0].template[0].service_account == google_service_account.atlas["server"].email
    error_message = "The service must run as the server"
  }
  assert {
    condition     = toset([for m in google_secret_manager_secret_iam_member.read : m.secret_id if m.member == google_service_account.atlas["server"].member]) == toset([for s in ["server", "sign_in", "database"] : google_secret_manager_secret.atlas[s].id])
    error_message = "The server may read its own password, the sign-in secret and the certificate, and nothing else"
  }
  assert {
    condition     = toset([for name, job in local.jobs : name if contains(values(job.secrets), "owner")]) == toset(["migrate", "account"])
    error_message = "Only these jobs may use the password of the owner"
  }

  # No secret is written down
  assert {
    condition = alltrue([for e in google_cloud_run_v2_service.atlas[0].template[0].containers[0].env :
    !can(regex("PASSWORD|SECRET", e.name)) || length(e.value_source) == 1])
    error_message = "Passwords must come from Secret Manager"
  }
  assert {
    condition     = one([for e in google_cloud_run_v2_service.atlas[0].template[0].containers[0].env : e.value if e.name == "ATLAS_ENVIRONMENT"]) == "test"
    error_message = "Development sign-in must be impossible here"
  }
}

run "without_a_repository_nobody_but_people_deploy" {
  command = plan
  assert {
    condition     = length(google_iam_workload_identity_pool.github) + length(google_service_account.deploy) + length(google_project_iam_member.deploy) == 0
    error_message = "The pipeline must be off unless it is asked for"
  }
}

run "the_pipeline" {
  command = apply
  variables {
    image             = "atlas@sha256:0000000000000000000000000000000000000000000000000000000000000000"
    sign_in_client    = "client"
    github_repository = "42"
  }
  assert {
    condition     = google_iam_workload_identity_pool_provider.checks[0].attribute_condition == "assertion.repository_id == '42' && assertion.ref == 'refs/heads/main' && assertion.workflow_ref.endsWith('/.github/workflows/checks.yml@refs/heads/main')"
    error_message = "Only the checks on main of this one repository may deploy"
  }
  assert {
    condition     = endswith(google_service_account_iam_member.github[0].member, "/attribute.repository_id/42")
    error_message = "Another repository could use the account"
  }
  assert {
    condition     = toset([for m in google_project_iam_member.deploy : m.role]) == toset(["roles/run.developer", google_project_iam_custom_role.backup[0].name])
    error_message = "The pipeline may do more in the project than it needs"
  }
  assert {
    condition     = toset(google_project_iam_custom_role.backup[0].permissions) == toset(["cloudsql.backupRuns.create", "cloudsql.backupRuns.get", "cloudsql.instances.get"])
    error_message = "The pipeline may only make backups"
  }
  assert {
    condition     = !contains([for m in google_secret_manager_secret_iam_member.read : m.member], google_service_account.deploy[0].member)
    error_message = "The pipeline must not read a secret itself"
  }
}
