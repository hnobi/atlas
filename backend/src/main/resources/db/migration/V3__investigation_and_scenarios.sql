-- Exceptions live in the stored report, so what people say about one refers to its ID there.
create table investigation_event (
  organisation_id uuid not null,
  id uuid primary key,
  run_id uuid not null,
  exception_id text not null,
  position bigint generated always as identity,
  kind text not null check (kind in ('COMMENT', 'ASSIGNMENT')),
  actor text not null,
  body text,
  assignee text, -- Null in an assignment means that nobody has it.
  recorded_at timestamptz not null default now(),
  check ((kind = 'COMMENT') = (body is not null)),
  check (kind = 'ASSIGNMENT' or assignee is null),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);
create index investigation_by_exception on investigation_event (run_id, exception_id, position);

create table scenario (
  organisation_id uuid not null,
  id uuid primary key,
  run_id uuid not null,
  equity_shock numeric not null check (equity_shock >= -1),
  usd_shock numeric not null check (usd_shock > -1),
  baseline_gbp numeric not null,
  equity_effect_gbp numeric not null,
  currency_effect_gbp numeric not null,
  model_version text not null,
  created_by text not null,
  created_at timestamptz not null default now(),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);

alter table manifest add column reason text; -- Why it was imported, if it corrects something.

alter table request_receipt drop constraint request_receipt_operation_check;
alter table request_receipt add constraint request_receipt_operation_check
  check (operation in ('IMPORT', 'RUN', 'COMMENT', 'ASSIGN', 'SCENARIO'));

do $$
declare
  name text;
begin
  foreach name in array array['investigation_event', 'scenario'] loop
    execute format('create trigger append_only before update or delete on %I '
      'for each row execute function refuse_change()', name);
    execute format('create trigger append_only_truncate before truncate on %I '
      'for each statement execute function refuse_change()', name);
  end loop;
end
$$;
