-- A run's review state is what these events and its publication say. It is stored nowhere else.
create table review_event (
  organisation_id uuid not null,
  id uuid primary key,
  run_id uuid not null,
  position bigint generated always as identity,
  action text not null check (action in ('SUBMIT', 'REJECT', 'APPROVE')),
  actor text not null,
  expected_version text not null, -- What the person was looking at.
  comment text,
  acknowledged_breaches text[] not null default '{}',
  decided_at timestamptz not null default now(),
  check (action = 'SUBMIT' or comment is not null),
  check (action = 'APPROVE' or acknowledged_breaches = '{}'),
  unique (organisation_id, run_id, id),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);
create index review_event_by_run on review_event (run_id, position);

create table artifact (
  organisation_id uuid not null references organisation,
  sha256 text not null,
  content bytea not null,
  created_at timestamptz not null default now(),
  primary key (organisation_id, sha256),
  check (sha256 = encode(sha256(content), 'hex'))
);

create table publication (
  organisation_id uuid not null,
  id uuid primary key,
  run_id uuid not null unique, -- One per run, whoever asks and however often.
  position bigint generated always as identity,
  approval_id uuid not null unique,
  approved_revision int not null,
  json_sha256 text not null,
  html_sha256 text not null,
  published_by text not null,
  published_at timestamptz not null default now(),
  foreign key (organisation_id, run_id) references run (organisation_id, id),
  foreign key (organisation_id, run_id, approval_id) references review_event (organisation_id, run_id, id),
  foreign key (organisation_id, json_sha256) references artifact (organisation_id, sha256),
  foreign key (organisation_id, html_sha256) references artifact (organisation_id, sha256)
);

-- Who took a whole report out of the system.
create table report_access (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  run_id uuid not null,
  actor text not null,
  kind text not null check (kind in ('STORED_REPORT', 'PUBLISHED_JSON', 'PUBLISHED_HTML')),
  accessed_at timestamptz not null default now(),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);

alter table request_receipt drop constraint request_receipt_operation_check;
alter table request_receipt add constraint request_receipt_operation_check
  check (operation in ('IMPORT', 'RUN', 'COMMENT', 'ASSIGN', 'SCENARIO', 'REVIEW', 'PUBLISH'));

do $$
declare
  name text;
begin
  foreach name in array array['review_event', 'artifact', 'publication', 'report_access'] loop
    execute format('create trigger append_only before update or delete on %I '
      'for each row execute function refuse_change()', name);
    execute format('create trigger append_only_truncate before truncate on %I '
      'for each statement execute function refuse_change()', name);
  end loop;
end
$$;
