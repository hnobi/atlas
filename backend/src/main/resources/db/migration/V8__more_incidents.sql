-- A scheduled import that can no longer be calculated, and a run whose policy or calendar was replaced.
alter table incident drop constraint incident_kind_check;
alter table incident add constraint incident_kind_check
  check (kind in ('MISSING_INPUT', 'REFUSED_INPUT', 'INBOX_UNAVAILABLE', 'CALENDAR_ENDING', 'CALCULATION_LATE',
    'CALCULATION_FAILED', 'RUN_BLOCKED', 'RUN_INVALID', 'IMPORT_REFUSED', 'RULES_REPLACED'));
