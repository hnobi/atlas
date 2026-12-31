# There is no check from outside: each one would wake the service, which then runs for 15 more minutes.
resource "google_monitoring_notification_channel" "email" {
  display_name = "Atlas"
  type         = "email"
  labels       = { email_address = var.alert_email }
  depends_on   = [google_project_service.used]
}

resource "google_monitoring_alert_policy" "errors" {
  display_name          = "Atlas reported an error"
  combiner              = "OR"
  notification_channels = [google_monitoring_notification_channel.email.id]
  conditions {
    display_name = "Error in the log of the service or a job"
    condition_matched_log {
      filter = "(resource.type=\"cloud_run_revision\" OR resource.type=\"cloud_run_job\") AND severity>=ERROR"
    }
  }
  alert_strategy {
    notification_rate_limit { period = "3600s" }
    auto_close = "86400s"
  }
}

# Google reports cost with a delay of up to a day or more. Running time shows the same earlier.
resource "google_monitoring_alert_policy" "awake" {
  display_name          = "Atlas ran for more than 6 of the last 24 hours"
  combiner              = "OR"
  notification_channels = [google_monitoring_notification_channel.email.id]
  conditions {
    display_name = "Billable time"
    condition_threshold {
      filter          = "resource.type=\"cloud_run_revision\" AND metric.type=\"run.googleapis.com/container/billable_instance_time\""
      comparison      = "COMPARISON_GT"
      threshold_value = 21600
      duration        = "0s"
      aggregations {
        alignment_period     = "86400s"
        per_series_aligner   = "ALIGN_DELTA"
        cross_series_reducer = "REDUCE_SUM"
      }
    }
  }
}

resource "google_billing_budget" "atlas" {
  billing_account = var.billing_account
  display_name    = "Atlas test"
  budget_filter { projects = ["projects/${data.google_project.this.number}"] }
  amount {
    specified_amount { units = tostring(var.budget) }
  }
  dynamic "threshold_rules" {
    for_each = [0.5, 0.8, 1]
    content { threshold_percent = threshold_rules.value }
  }
  all_updates_rule { monitoring_notification_channels = [google_monitoring_notification_channel.email.id] }
  depends_on = [google_project_service.used]
}
