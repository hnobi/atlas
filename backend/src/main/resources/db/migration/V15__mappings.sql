-- How to read one kind of export. The file of a version is kept as it was given and never changes.
create table mapping_version (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  source_id bigint not null,
  name text not null,
  version text not null,
  role text not null,
  sha256 text not null,
  edited_by text not null,
  edited_at timestamptz not null default now(),
  unique (organisation_id, name, version),
  unique (organisation_id, id),
  unique (organisation_id, id, edited_by),
  foreign key (organisation_id, source_id) references source (organisation_id, id),
  foreign key (organisation_id, sha256) references source_file (organisation_id, sha256)
);

-- Another person has compared the mapping with an authorised sample. The latest activation of a name counts, so going
-- back to an earlier version is one more row.
create table mapping_activation (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  mapping_version_id bigint not null,
  edited_by text not null,
  activated_by text not null,
  evidence text not null,
  activated_at timestamptz not null default now(),
  check (lower(activated_by) <> lower(edited_by)),
  foreign key (organisation_id, mapping_version_id, edited_by)
    references mapping_version (organisation_id, id, edited_by)
);
create index mapping_activation_by_version on mapping_activation (mapping_version_id, id desc);

-- What became of an uploaded export. The checksum is that of the canonical file, and missing if a row was rejected.
-- Entry n of origins is the row of the export that row n of the canonical file was made from.
create table lineage (
  organisation_id uuid not null,
  raw_file_id uuid primary key,
  mapping_version_id bigint not null,
  sha256 text,
  rows_sent integer not null check (rows_sent >= 0),
  rows_rejected integer not null check (rows_rejected >= 0),
  origins integer[] not null,
  check ((sha256 is null) = (rows_rejected > 0)),
  foreign key (organisation_id, raw_file_id) references raw_file (organisation_id, id),
  foreign key (organisation_id, mapping_version_id) references mapping_version (organisation_id, id),
  foreign key (organisation_id, sha256) references source_file (organisation_id, sha256)
);

do $$
declare
  t text;
begin
  foreach t in array array['mapping_version', 'mapping_activation', 'lineage'] loop
    execute format('create trigger append_only before update or delete on %I '
      'for each row execute function refuse_change()', t);
    execute format('create trigger append_only_truncate before truncate on %I '
      'for each statement execute function refuse_change()', t);
  end loop;
end
$$;
