-- One uploaded file as it arrived. Its bytes are in source_file, which holds the same content once. Every arrival gets
-- its own row, because the same bytes may be a correct statement of two days.
create table raw_file (
  organisation_id uuid not null,
  id uuid primary key,
  book_id uuid not null,
  sha256 text not null,
  name text not null, -- As the sender called it.
  size_bytes bigint not null,
  uploaded_by text not null,
  received_at timestamptz not null,
  unique (organisation_id, id),
  foreign key (organisation_id, book_id) references book (organisation_id, id),
  foreign key (organisation_id, sha256) references source_file (organisation_id, sha256)
);
create index raw_file_by_content on raw_file (book_id, sha256, received_at);
create index raw_file_by_person on raw_file (uploaded_by, received_at);

-- The files collected for one session. A draft that may change until it becomes an import.
create table workspace (
  organisation_id uuid not null,
  id uuid primary key,
  book_id uuid not null,
  closing_session date not null,
  version integer not null default 1,
  knowledge_cutoff timestamptz, -- When somebody checked it. Every change takes it away again.
  checked_sha256 text, -- Of the manifest that was checked, so nothing else can be confirmed.
  manifest_id uuid,
  unique (organisation_id, id),
  check ((knowledge_cutoff is null) = (checked_sha256 is null)),
  check (manifest_id is null or checked_sha256 is not null),
  foreign key (organisation_id, book_id) references book (organisation_id, id),
  foreign key (organisation_id, manifest_id) references manifest (organisation_id, id)
);
create unique index workspace_open on workspace (book_id, closing_session) where manifest_id is null;

-- What a file is used for, and what its source states about it. Nothing here is filled in by Atlas.
create table raw_file_use (
  organisation_id uuid not null,
  workspace_id uuid not null,
  role text not null,
  session date not null,
  raw_file_id uuid primary key,
  producing_system text,
  export_id text,
  exported_at timestamptz,
  row_count integer check (row_count >= 0),
  complete boolean not null default false,
  removed_at timestamptz, -- The server can delete nothing, so what was taken out stays visible here.
  foreign key (organisation_id, workspace_id) references workspace (organisation_id, id),
  foreign key (organisation_id, raw_file_id) references raw_file (organisation_id, id)
);

create unique index raw_file_use_place on raw_file_use (workspace_id, role, session) where removed_at is null;

create trigger append_only before update or delete on raw_file for each row execute function refuse_change();
create trigger append_only_truncate before truncate on raw_file for each statement execute function refuse_change();

-- Once confirmed, a workspace shows what was imported.
create function refuse_confirmed() returns trigger language plpgsql as $$
begin
  if tg_table_name = 'workspace' then
    if old.manifest_id is not null then
      raise exception 'A confirmed workspace never changes';
    end if;
  else
    if tg_op = 'UPDATE' and old.removed_at is not null then
      raise exception 'A file that was taken out stays out';
    end if;
    if exists (select from workspace where id = new.workspace_id and manifest_id is not null) then
      raise exception 'The files of a confirmed workspace never change';
    end if;
  end if;
  return new;
end
$$;
create trigger confirmed before update on workspace for each row execute function refuse_confirmed();
create trigger confirmed before insert or update on raw_file_use
  for each row execute function refuse_confirmed();
create trigger no_delete before delete on workspace for each row execute function refuse_change();
create trigger no_delete before delete on raw_file_use for each row execute function refuse_change();
create trigger append_only_truncate before truncate on workspace for each statement execute function refuse_change();
create trigger append_only_truncate before truncate on raw_file_use for each statement execute function refuse_change();

alter table request_receipt drop constraint request_receipt_operation_check;
alter table request_receipt add constraint request_receipt_operation_check
  check (operation in ('IMPORT', 'RUN', 'COMMENT', 'ASSIGN', 'SCENARIO', 'REVIEW', 'PUBLISH', 'UPLOAD'));
