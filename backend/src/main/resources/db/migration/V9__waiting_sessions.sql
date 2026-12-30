-- A session that opens from one corrected since, and an import that nobody has calculated.
alter table incident drop constraint incident_kind_check;
alter table incident add constraint incident_kind_check
  check (kind in ('MISSING_INPUT', 'REFUSED_INPUT', 'INBOX_UNAVAILABLE', 'CALENDAR_ENDING', 'CALCULATION_LATE',
    'CALCULATION_FAILED', 'RUN_BLOCKED', 'RUN_INVALID', 'IMPORT_REFUSED', 'RULES_REPLACED', 'OPENING_SUPERSEDED',
    'IMPORT_WAITING'));

-- To find the run made from an import without reading every run of the book.
create index run_by_manifest on run (manifest_id);
create index run_by_manifest_digest on run (book_id, manifest_sha256);
