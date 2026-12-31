# The database has no public address. Only this network reaches it, and only encrypted.
resource "google_compute_network" "atlas" {
  name                    = "atlas"
  auto_create_subnetworks = false
  depends_on              = [google_project_service.used]
}

resource "google_compute_subnetwork" "run" {
  name          = "atlas-run"
  network       = google_compute_network.atlas.id
  ip_cidr_range = "10.10.0.0/26" # The smallest that Cloud Run accepts.
}

resource "google_compute_global_address" "database" {
  name          = "atlas-database"
  network       = google_compute_network.atlas.id
  purpose       = "VPC_PEERING"
  address_type  = "INTERNAL"
  address       = "10.20.0.0"
  prefix_length = 24
}

resource "google_service_networking_connection" "database" {
  network                 = google_compute_network.atlas.id
  service                 = "servicenetworking.googleapis.com"
  reserved_peering_ranges = [google_compute_global_address.database.name]
}

resource "google_sql_database_instance" "atlas" {
  name                = "atlas"
  database_version    = "POSTGRES_17"
  deletion_protection = true

  settings {
    edition                     = "ENTERPRISE" # Without this, version 17 gets the larger edition.
    tier                        = "db-f1-micro"
    availability_type           = "ZONAL"
    disk_type                   = "PD_SSD"
    disk_size                   = 10
    disk_autoresize_limit       = 20
    deletion_protection_enabled = true

    ip_configuration {
      ipv4_enabled    = false
      private_network = google_compute_network.atlas.id
      ssl_mode        = "ENCRYPTED_ONLY"
      server_ca_mode  = "GOOGLE_MANAGED_INTERNAL_CA" # One for this instance alone, so checking it is enough.
    }
    backup_configuration {
      enabled    = true
      start_time = "02:00"
      backup_retention_settings { retained_backups = 7 }
    }
  }
  depends_on = [google_service_networking_connection.database]
}

resource "google_sql_database" "atlas" {
  name     = "atlas"
  instance = google_sql_database_instance.atlas.name
}

# The owner, for migrations only. The account of the server is made with SQL, because one made here could do more.
resource "google_sql_user" "owner" {
  name                = "atlas"
  instance            = google_sql_database_instance.atlas.name
  password_wo         = ephemeral.google_secret_manager_secret_version.owner.secret_data
  password_wo_version = local.password_version
}
