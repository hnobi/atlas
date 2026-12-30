-- Who may do what with a book. A revoked grant is kept, so past access can be explained.
create table book_grant (
  organisation_id uuid not null,
  id uuid primary key default gen_random_uuid(),
  book_id uuid not null,
  subject_id text not null, -- The "sub" claim from the identity provider.
  role text not null check (role in ('OPERATIONS', 'ANALYST', 'REVIEWER', 'PORTFOLIO_MANAGER')),
  granted_at timestamptz not null default now(),
  revoked_at timestamptz,
  foreign key (organisation_id, book_id) references book (organisation_id, id)
);
create unique index book_grant_current on book_grant (book_id, subject_id, role) where revoked_at is null;
create index book_grant_by_subject on book_grant (subject_id) where revoked_at is null;

-- An accepted import. The manifest pins its files by digest, so its own digest identifies the whole set.
create table manifest (
  organisation_id uuid not null,
  id uuid primary key,
  book_id uuid not null,
  sha256 text not null,
  imported_by text not null,
  received_at timestamptz not null default now(),
  unique (organisation_id, id),
  unique (book_id, sha256),
  foreign key (organisation_id, book_id) references book (organisation_id, id),
  foreign key (organisation_id, sha256) references source_file (organisation_id, sha256)
);

create table manifest_file (
  organisation_id uuid not null,
  manifest_id uuid not null,
  name text not null,
  sha256 text not null,
  primary key (manifest_id, name),
  foreign key (organisation_id, manifest_id) references manifest (organisation_id, id),
  foreign key (organisation_id, sha256) references source_file (organisation_id, sha256)
);

-- What each request key produced, so a retry gets the same answer and does nothing twice.
create table request_receipt (
  organisation_id uuid not null,
  book_id uuid not null,
  actor text not null,
  operation text not null check (operation in ('IMPORT', 'RUN')),
  idempotency_key text not null,
  payload_digest text not null,
  result_id uuid not null,
  recorded_at timestamptz not null default now(),
  primary key (book_id, actor, operation, idempotency_key),
  foreign key (organisation_id, book_id) references book (organisation_id, id)
);

-- Runs stored before this column existed could only come from the command line.
alter table run add column submitted_by text not null default 'command line';
alter table run alter column submitted_by drop default;

do $$
declare
  name text;
begin
  foreach name in array array['manifest', 'manifest_file', 'request_receipt'] loop
    execute format('create trigger append_only before update or delete on %I '
      'for each row execute function refuse_change()', name);
    execute format('create trigger append_only_truncate before truncate on %I '
      'for each statement execute function refuse_change()', name);
  end loop;
end
$$;
