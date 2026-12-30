-- The policies and calendars that an administrator has registered for a book. An import can only refer to them. A
-- version never changes, and the latest row of a kind is the latest version.
create table book_reference (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  book_id uuid not null,
  kind text not null check (kind in ('POLICY', 'CALENDAR')),
  name text not null,
  version text not null,
  sha256 text not null,
  registered_at timestamptz not null default now(),
  unique (book_id, kind, name, version),
  foreign key (organisation_id, book_id) references book (organisation_id, id),
  foreign key (organisation_id, sha256) references source_file (organisation_id, sha256)
);

create trigger append_only before update or delete on book_reference
  for each row execute function refuse_change();
create trigger append_only_truncate before truncate on book_reference
  for each statement execute function refuse_change();

-- To follow a correction to every later session.
create index run_by_previous on run (previous_run_id);
