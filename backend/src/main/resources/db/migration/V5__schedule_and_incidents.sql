-- When the files of each session are due and where they arrive. The latest row of a book applies.
create table schedule (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  book_id uuid not null,
  active boolean not null,
  calendar_sha256 text,
  first_session date,      -- The first closing session that is expected.
  deadline_minutes int check (deadline_minutes > 0), -- After the exchange closes.
  inbox text,
  recorded_at timestamptz not null default now(),
  check (num_nulls(calendar_sha256, first_session, deadline_minutes, inbox) = case when active then 0 else 4 end),
  foreign key (organisation_id, book_id) references book (organisation_id, id),
  foreign key (organisation_id, calendar_sha256) references source_file (organisation_id, sha256)
);
create index schedule_by_book on schedule (book_id, id desc);

-- A scheduler that has stopped cannot report itself, so the time of its last check is kept.
create table schedule_check (
  organisation_id uuid not null,
  book_id uuid primary key,
  checked_at timestamptz not null,
  foreign key (organisation_id, book_id) references book (organisation_id, id)
);

-- Something that needs a person. Closed when it is no longer true, and never deleted.
create table incident (
  organisation_id uuid not null,
  id uuid primary key default gen_random_uuid(),
  book_id uuid not null,
  kind text not null check (kind in ('MISSING_INPUT', 'REFUSED_INPUT', 'INBOX_UNAVAILABLE', 'CALENDAR_ENDING',
    'CALCULATION_LATE', 'CALCULATION_FAILED', 'RUN_BLOCKED', 'RUN_INVALID')),
  subject text not null, -- What it is about: a session, a folder, a run or a calendar.
  session date,
  run_id uuid,
  opened_at timestamptz not null,
  resolved_at timestamptz,
  open_alert_at timestamptz,
  resolved_alert_at timestamptz,
  foreign key (organisation_id, book_id) references book (organisation_id, id),
  foreign key (organisation_id, book_id, run_id) references run (organisation_id, book_id, id)
);
create unique index incident_open on incident (book_id, kind, subject) where resolved_at is null;
create index incident_to_alert on incident (opened_at)
  where open_alert_at is null or resolved_at is not null and resolved_alert_at is null;

create function keep_incident() returns trigger language plpgsql as $$
begin
  if tg_op = 'UPDATE'
      and (new.id, new.book_id, new.kind, new.subject, new.opened_at)
        is not distinct from (old.id, old.book_id, old.kind, old.subject, old.opened_at)
      and (old.resolved_at is null or new.resolved_at is not distinct from old.resolved_at) then
    return new;
  end if;
  raise exception 'An incident can only be resolved';
end
$$;
create trigger keep_incident before update or delete on incident for each row execute function keep_incident();

create trigger append_only before update or delete on schedule for each row execute function refuse_change();
create trigger append_only_truncate before truncate on schedule for each statement execute function refuse_change();
create trigger append_only_truncate before truncate on incident for each statement execute function refuse_change();
