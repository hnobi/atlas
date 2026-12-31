# Passwords are made here and written once. Neither the plan nor the state holds them. To replace them, raise the
# version, apply, and run the jobs atlas-account and a new revision of the service.
locals {
  password_version = 1
  secrets = {
    owner    = "atlas-db-owner"
    server   = "atlas-db-server"
    sign_in  = "atlas-sign-in" # Its value comes from the Google console, by hand.
    database = "atlas-db-ca"   # Not secret. Cloud Run mounts files from here only.
  }
}

resource "google_secret_manager_secret" "atlas" {
  for_each  = local.secrets
  secret_id = each.value
  replication {
    user_managed {
      replicas { location = var.region }
    }
  }
  depends_on = [google_project_service.used]
}

ephemeral "random_password" "database" {
  for_each = toset(["owner", "server"])
  length   = 32
  special  = false
}

resource "google_secret_manager_secret_version" "password" {
  for_each               = toset(["owner", "server"])
  secret                 = google_secret_manager_secret.atlas[each.key].id
  secret_data_wo         = ephemeral.random_password.database[each.key].result
  secret_data_wo_version = local.password_version
}

resource "google_secret_manager_secret_version" "database" {
  secret      = google_secret_manager_secret.atlas["database"].id
  secret_data = google_sql_database_instance.atlas.server_ca_cert[0].cert
}

# Read back, because a new random password is made at every run and only the first one was stored.
ephemeral "google_secret_manager_secret_version" "owner" {
  secret  = google_secret_manager_secret.atlas["owner"].id
  version = google_secret_manager_secret_version.password["owner"].version
}

# Who may read what. The server never sees the password of the owner.
resource "google_service_account" "atlas" {
  for_each    = { server = "Runs Atlas", owner = "Migrates the database" }
  account_id  = "atlas-${each.key}"
  description = each.value
  depends_on  = [google_project_service.used]
}

resource "google_secret_manager_secret_iam_member" "read" {
  for_each = {
    server_server   = ["server", "server"]
    server_sign_in  = ["server", "sign_in"]
    server_database = ["server", "database"]
    owner_owner     = ["owner", "owner"]
    owner_server    = ["owner", "server"]
    owner_database  = ["owner", "database"]
  }
  secret_id = google_secret_manager_secret.atlas[each.value[1]].id
  role      = "roles/secretmanager.secretAccessor"
  member    = google_service_account.atlas[each.value[0]].member
}
