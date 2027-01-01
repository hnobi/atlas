-- From which day an organisation collects the reference rates of the European Central Bank. Nothing is asked without
-- it. The latest row of an organisation applies.
create table rate_collection (
  organisation_id uuid not null references organisation,
  id bigint generated always as identity primary key,
  active boolean not null,
  first_day date,
  recorded_at timestamptz not null default now(),
  check (active = (first_day is not null)),
  unique (organisation_id, id)
);
create index rate_collection_latest on rate_collection (organisation_id, id desc);

-- A job calculates a run or downloads rates. The position was unique already, and a download has no run.
alter table job drop constraint job_pkey;
alter table job alter column run_id drop not null;
alter table job add primary key (queue_position);
alter table job add constraint job_run_id_key unique (run_id);
alter table job add column kind text not null default 'CALCULATION' check (kind in ('CALCULATION', 'RATES'));
alter table job add column rate_collection_id bigint;
alter table job add column from_day date;
alter table job add column to_day date check (to_day >= from_day);
alter table job add column planned_at timestamptz;
alter table job add constraint job_kind_fields check (
  num_nulls(run_id) = case kind when 'CALCULATION' then 0 else 1 end
  and num_nulls(rate_collection_id, from_day, to_day, planned_at) = case kind when 'CALCULATION' then 4 else 0 end);
alter table job add foreign key (organisation_id, rate_collection_id) references rate_collection (organisation_id, id);
alter table job add unique (organisation_id, queue_position);
-- Two downloads at once could both give a rate its next version.
create unique index job_one_download on job (organisation_id) where kind = 'RATES' and state in ('QUEUED', 'RUNNING');

-- An answer, kept before anything in it is understood.
create table fx_download (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  job_position bigint not null,
  address text not null,
  sha256 text not null,
  asked_at timestamptz not null,
  answered_at timestamptz not null,
  unique (organisation_id, id),
  foreign key (organisation_id, job_position) references job (organisation_id, queue_position),
  foreign key (organisation_id, sha256) references source_file (organisation_id, sha256)
);

-- One unit of the base currency in the quote currency. A rate that the provider changed is one more version, and the
-- next version is what replaces this one. The provider does not say when a rate became available, so that is not here.
create table fx_observation (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  download_id bigint not null,
  row_number integer not null check (row_number > 0),
  provider text not null check (provider = 'ECB'),
  session date not null,
  base_ccy text not null check (base_ccy = 'EUR'),
  quote_ccy text not null check (quote_ccy ~ '^[A-Z]{3}$'),
  rate numeric not null check (rate > 0),
  observed_at timestamptz, -- As far as the answer states it.
  version integer not null check (version > 0),
  recorded_at timestamptz not null default now(),
  unique (organisation_id, provider, session, base_ccy, quote_ccy, version),
  foreign key (organisation_id, download_id) references fx_download (organisation_id, id)
);
-- Every list of runs asks for the changed rates, and there are very few.
create index fx_observation_changed on fx_observation (organisation_id) where version > 1;

do $$
declare
  t text;
begin
  foreach t in array array['rate_collection', 'fx_download', 'fx_observation'] loop
    execute format('create trigger append_only before update or delete on %I '
      'for each row execute function refuse_change()', t);
    execute format('create trigger append_only_truncate before truncate on %I '
      'for each statement execute function refuse_change()', t);
  end loop;
end
$$;

-- A rate that did not arrive, and a run that used one the provider has changed since.
alter table incident drop constraint incident_kind_check;
alter table incident add constraint incident_kind_check
  check (kind in ('MISSING_INPUT', 'REFUSED_INPUT', 'INBOX_UNAVAILABLE', 'CALENDAR_ENDING', 'CALCULATION_LATE',
    'CALCULATION_FAILED', 'RUN_BLOCKED', 'RUN_INVALID', 'IMPORT_REFUSED', 'RULES_REPLACED', 'OPENING_SUPERSEDED',
    'IMPORT_WAITING', 'RATE_MISSING', 'RATE_REPLACED'));
