locals {
  postgres = "docker.io/library/postgres:17-alpine@sha256:84962f84a57fd2e6333de040999ad81cb6497e10bbf428579955fec06c5db325"
  deployed = var.image == null ? 0 : 1
  # Known before the service exists, and needed for the sign-in client.
  address = "https://atlas-${data.google_project.this.number}.${var.region}.run.app"

  database = {
    ATLAS_DB_URL  = "jdbc:postgresql://${google_sql_database_instance.atlas.private_ip_address}:5432/atlas?sslmode=verify-ca&sslrootcert=/run/atlas/ca.pem"
    ATLAS_DB_WAIT = "150" # The network of a new container can need a minute or more.
  }

  jobs = {
    migrate = {
      runs_as  = "owner", image = var.image, command = null, args = ["migrate"]
      settings = merge(local.database, { ATLAS_DB_USER = "atlas" })
      secrets  = { ATLAS_DB_PASSWORD = "owner" }
    }
    account = {
      runs_as = "owner", image = local.postgres, args = null
      command = ["sh", "-euc", <<-SH
        for i in $(seq 30); do pg_isready -q && break; sleep 5; done
        printf '%s' "$ACCOUNT_SQL" | psql -qX -v ON_ERROR_STOP=1 -v password="$SERVER_PASSWORD"
      SH
      ]
      settings = {
        PGHOST        = google_sql_database_instance.atlas.private_ip_address
        PGDATABASE    = "atlas"
        PGUSER        = "atlas"
        PGSSLMODE     = "verify-ca"
        PGSSLROOTCERT = "/run/atlas/ca.pem"
        ACCOUNT_SQL   = file("${path.module}/../server-account.sql")
      }
      secrets = { PGPASSWORD = "owner", SERVER_PASSWORD = "server" }
    }
    # Any other command, given when it is run. Example: --args="grant,Example organisation,Training mandate,…,ANALYST"
    command = {
      runs_as  = "server", image = var.image, command = null, args = ["status"]
      settings = merge(local.database, { ATLAS_DB_USER = "atlas_server" })
      secrets  = { ATLAS_DB_PASSWORD = "server" }
    }
    # Recalculates every stored run with a new release, before that one starts.
    check = {
      runs_as  = "server", image = var.image, command = null, args = ["verify"]
      settings = merge(local.database, { ATLAS_DB_USER = "atlas_server" })
      secrets  = { ATLAS_DB_PASSWORD = "server" }
    }
    # The fabricated example, without runs: people import the files themselves.
    example = {
      runs_as = "server", image = var.image, args = null
      command = ["sh", "-euc", <<-SH
        atlas register "Example organisation" "Training mandate"
        printf '%s' "$POLICY" > /tmp/policy.json
        printf '%s' "$CALENDAR" > /tmp/calendar.json
        atlas register-policy "Example organisation" "Training mandate" /tmp/policy.json
        atlas register-calendar "Example organisation" "Training mandate" /tmp/calendar.json
      SH
      ]
      settings = merge(local.database, {
        ATLAS_DB_USER = "atlas_server"
        POLICY        = file("${path.module}/../../example/batches/policy.json")
        CALENDAR      = file("${path.module}/../../example/batches/calendar.json")
      })
      secrets = { ATLAS_DB_PASSWORD = "server" }
    }
  }
}

data "google_project" "this" {}

resource "google_project_service" "used" {
  for_each = toset(["artifactregistry", "billingbudgets", "compute", "iam", "iamcredentials", "logging", "monitoring",
  "run", "secretmanager", "servicenetworking", "sqladmin", "sts"])
  service            = "${each.value}.googleapis.com"
  disable_on_destroy = false
}

resource "google_artifact_registry_repository" "atlas" {
  repository_id = "atlas"
  format        = "DOCKER"
  location      = var.region
  # Tags may move, or old images could never be deleted. Nothing is deployed by its tag.
  vulnerability_scanning_config { enablement_config = "DISABLED" } # Costs per image, and checks/scan.sh does it.
  cleanup_policies {
    id     = "keep-recent"
    action = "KEEP"
    most_recent_versions { keep_count = 5 }
  }
  cleanup_policies {
    id     = "delete-old"
    action = "DELETE"
    condition { older_than = "2592000s" }
  }
  depends_on = [google_project_service.used]
}

resource "google_cloud_run_v2_service" "atlas" {
  count                = local.deployed
  name                 = "atlas"
  location             = var.region
  invoker_iam_disabled = true  # Atlas has its own sign-in. Google's would need an account for the start page.
  deletion_protection  = false # Holds no data.

  template {
    service_account = google_service_account.atlas["server"].email
    timeout         = "120s"
    scaling {
      min_instance_count = 0 # Stops when nobody is there, about 15 minutes later.
      max_instance_count = 1 # Sessions are in memory. This is also the limit of the cost.
    }
    vpc_access {
      egress = "PRIVATE_RANGES_ONLY"
      network_interfaces {
        network    = google_compute_network.atlas.id
        subnetwork = google_compute_subnetwork.run.id
      }
    }
    containers {
      image = var.image
      resources {
        limits            = { cpu = "1", memory = "2Gi" }
        cpu_idle          = false # The worker calculates between requests.
        startup_cpu_boost = true
      }
      ports { container_port = 8080 }
      startup_probe {
        http_get { path = "/health/ready" }
        period_seconds    = 5
        timeout_seconds   = 2
        failure_threshold = 48 # Four minutes, the most that Cloud Run allows.
      }
      liveness_probe {
        http_get { path = "/health/live" }
        period_seconds = 30
      }
      dynamic "env" {
        for_each = merge(local.database, {
          ATLAS_DB_USER        = "atlas_server"
          ATLAS_DB_POOL        = "5" # The smallest database accepts about 25, and two revisions overlap.
          ATLAS_ENVIRONMENT    = "test"
          ATLAS_LISTEN         = "container"
          ATLAS_OIDC_ISSUER    = "https://accounts.google.com"
          ATLAS_OIDC_CLIENT_ID = var.sign_in_client
          JAVA_TOOL_OPTIONS    = "-XX:MaxRAMPercentage=60"
        })
        content {
          name  = env.key
          value = env.value
        }
      }
      dynamic "env" {
        for_each = { ATLAS_DB_PASSWORD = "server", ATLAS_OIDC_CLIENT_SECRET = "sign_in" }
        content {
          name = env.key
          value_source {
            secret_key_ref {
              secret  = google_secret_manager_secret.atlas[env.value].secret_id
              version = "latest"
            }
          }
        }
      }
      volume_mounts {
        name       = "database"
        mount_path = "/run/atlas"
      }
    }
    volumes {
      name = "database"
      secret {
        secret = google_secret_manager_secret.atlas["database"].secret_id
        items {
          path    = "ca.pem"
          version = "latest"
        }
      }
    }
  }
  # infra/deploy.sh decides which release runs and who sees it. A setting changed here needs it afterwards.
  lifecycle { ignore_changes = [client, client_version, traffic, template[0].containers[0].image] }
  depends_on = [google_secret_manager_secret_iam_member.read, google_secret_manager_secret_version.database]
}

resource "google_cloud_run_v2_job" "atlas" {
  for_each            = { for name, job in local.jobs : name => job if local.deployed == 1 }
  name                = "atlas-${each.key}"
  location            = var.region
  deletion_protection = false

  template {
    template {
      service_account = google_service_account.atlas[each.value.runs_as].email
      max_retries     = 0 # A person looks first.
      timeout         = "900s"
      vpc_access {
        egress = "PRIVATE_RANGES_ONLY"
        network_interfaces {
          network    = google_compute_network.atlas.id
          subnetwork = google_compute_subnetwork.run.id
        }
      }
      containers {
        image   = each.value.image
        command = each.value.command
        args    = each.value.args
        resources { limits = { cpu = "1", memory = "2Gi" } }
        dynamic "env" {
          for_each = each.value.settings
          content {
            name  = env.key
            value = env.value
          }
        }
        dynamic "env" {
          for_each = each.value.secrets
          content {
            name = env.key
            value_source {
              secret_key_ref {
                secret  = google_secret_manager_secret.atlas[env.value].secret_id
                version = "latest"
              }
            }
          }
        }
        volume_mounts {
          name       = "database"
          mount_path = "/run/atlas"
        }
      }
      volumes {
        name = "database"
        secret {
          secret = google_secret_manager_secret.atlas["database"].secret_id
          items {
            path    = "ca.pem"
            version = "latest"
          }
        }
      }
    }
  }
  # As above. This holds for the image of atlas-account too: to change that one, use -replace.
  lifecycle { ignore_changes = [client, client_version, template[0].template[0].containers[0].image] }
  depends_on = [google_secret_manager_secret_iam_member.read, google_secret_manager_secret_version.database,
  google_sql_user.owner, google_sql_database.atlas]
}
