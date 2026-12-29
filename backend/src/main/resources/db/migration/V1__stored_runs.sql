-- Every business row carries organisation_id, and every foreign key includes it, so a row cannot refer to
-- another organisation's data. Amounts use unconstrained numeric, which keeps every digit and the scale.

create table organisation (
  id uuid primary key default gen_random_uuid(),
  name text not null unique
);

create table book (
  organisation_id uuid not null references organisation,
  id uuid primary key default gen_random_uuid(),
  name text not null,
  base_ccy text not null default 'GBP' check (base_ccy = 'GBP'),
  revision bigint not null default 0, -- Rises with every accepted run.
  unique (organisation_id, id),
  unique (organisation_id, name)
);

-- Exact input bytes. The same content is stored once per organisation.
create table source_file (
  organisation_id uuid not null references organisation,
  sha256 text not null,
  content bytea not null,
  received_at timestamptz not null default now(),
  primary key (organisation_id, sha256),
  check (sha256 = encode(sha256(content), 'hex'))
);

create table run (
  organisation_id uuid not null,
  id uuid primary key,
  book_id uuid not null,
  opening_session date not null,
  closing_session date not null,
  revision int not null check (revision > 0),
  supersedes_id uuid unique, -- The run for the same sessions that this one corrects.
  previous_run_id uuid,      -- The run whose close this one opens from, fixed when submitted.
  input_digest text not null,
  canonical_input text not null,
  manifest_sha256 text not null,
  knowledge_cutoff timestamptz not null,
  build_version text not null,
  recorded_at timestamptz not null default now(),
  check (opening_session < closing_session),
  check ((revision = 1) = (supersedes_id is null)),
  unique (organisation_id, id),
  unique (organisation_id, book_id, id),
  unique (book_id, input_digest),
  unique (book_id, opening_session, closing_session, revision),
  foreign key (organisation_id, book_id) references book (organisation_id, id),
  foreign key (organisation_id, manifest_sha256) references source_file (organisation_id, sha256),
  foreign key (organisation_id, book_id, supersedes_id) references run (organisation_id, book_id, id),
  foreign key (organisation_id, book_id, previous_run_id) references run (organisation_id, book_id, id)
);
create index run_by_book_and_date on run (book_id, closing_session desc, id);

create table run_input (
  organisation_id uuid not null,
  run_id uuid not null,
  name text not null,
  sha256 text not null,
  primary key (run_id, name),
  foreign key (organisation_id, run_id) references run (organisation_id, id),
  foreign key (organisation_id, sha256) references source_file (organisation_id, sha256)
);

create table job (
  organisation_id uuid not null,
  run_id uuid primary key,
  queue_position bigint generated always as identity,
  state text not null default 'QUEUED' check (state in ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
  attempts int not null default 0,
  fencing_token bigint not null default 0, -- Rises with every claim. Only the latest holder may finish.
  lease_until timestamptz,
  worker text,
  available_at timestamptz not null default now(),
  last_error text,
  check ((state = 'RUNNING') = (lease_until is not null)),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);
create index job_ready on job (available_at, queue_position) where state in ('QUEUED', 'RUNNING');

create table run_result (
  organisation_id uuid not null,
  run_id uuid primary key,
  data_state text not null check (data_state in ('INVALID', 'BLOCKED', 'READY_FOR_REVIEW')),
  risk_state text not null check (risk_state in ('UNAVAILABLE', 'PROVISIONAL', 'CLEAR', 'BREACH')),
  report text not null, -- The exact report, returned byte for byte.
  closing_cash_usd numeric,
  closing_usd_per_eur numeric,
  closing_gbp_per_eur numeric,
  computed_at timestamptz not null default now(),
  check ((data_state = 'INVALID') = (risk_state = 'UNAVAILABLE')),
  check ((data_state = 'BLOCKED') = (risk_state = 'PROVISIONAL')),
  check (num_nulls(closing_cash_usd, closing_usd_per_eur, closing_gbp_per_eur)
    = case when data_state = 'INVALID' then 3 else 0 end),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);

create table holding_result (
  organisation_id uuid not null,
  run_id uuid not null references run_result,
  instrument_id text not null,
  report_position int not null,
  units numeric not null,
  closing_price_usd numeric not null,
  primary key (run_id, instrument_id),
  unique (run_id, report_position),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);

-- Inputs and results are facts about the past. Corrections are new rows.
create function refuse_change() returns trigger language plpgsql as $$
begin
  raise exception '% is append-only', tg_table_name;
end
$$;

do $$
declare
  name text;
begin
  foreach name in array array['source_file', 'run', 'run_input', 'run_result', 'holding_result'] loop
    execute format('create trigger append_only before update or delete on %I '
      'for each row execute function refuse_change()', name);
    execute format('create trigger append_only_truncate before truncate on %I '
      'for each statement execute function refuse_change()', name);
  end loop;
end
$$;
