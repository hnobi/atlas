-- Where records come from, as an organisation declares it. The file of a version is kept as it was given.
create table source (
  organisation_id uuid not null references organisation,
  id bigint generated always as identity primary key,
  name text not null, -- As manifests give it in producing_system.
  unique (organisation_id, id)
);
create unique index source_by_name on source (organisation_id, lower(name));

create table source_version (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  source_id bigint not null,
  version text not null,
  sha256 text not null,
  declared_by text not null,
  declared_at timestamptz not null default now(),
  unique (source_id, version),
  unique (organisation_id, id, declared_by),
  foreign key (organisation_id, source_id) references source (organisation_id, id),
  foreign key (organisation_id, sha256) references source_file (organisation_id, sha256)
);

-- Another person has seen evidence for the declaration. It ends, because operators and suppliers change. The latest
-- confirmation of a version counts, so one can also be ended early.
create table source_confirmation (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  source_version_id bigint not null,
  declared_by text not null,
  confirmed_by text not null,
  evidence text not null,
  valid_until date not null,
  confirmed_at timestamptz not null default now(),
  check (lower(confirmed_by) <> lower(declared_by)),
  foreign key (organisation_id, source_version_id, declared_by)
    references source_version (organisation_id, id, declared_by)
);
create index source_confirmation_by_version on source_confirmation (source_version_id, id desc);

-- How independent the record behind each check was when the run was calculated. It stands beside the report, which only
-- its files and method decide. A run without rows was calculated before sources could be registered, or has no figures.
create table run_independence (
  organisation_id uuid not null,
  run_id uuid not null,
  fact text not null check (fact in ('UNITS', 'CASH', 'EXTERNAL_VALUATION')),
  level text not null check (level in ('INDEPENDENT', 'SHARED_SOURCE', 'SAME_PARTY', 'UNKNOWN', 'MISSING')),
  reason text not null,
  primary key (run_id, fact),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);

do $$
declare
  t text;
begin
  foreach t in array array['source', 'source_version', 'source_confirmation', 'run_independence'] loop
    execute format('create trigger append_only before update or delete on %I '
      'for each row execute function refuse_change()', t);
    execute format('create trigger append_only_truncate before truncate on %I '
      'for each statement execute function refuse_change()', t);
  end loop;
end
$$;
