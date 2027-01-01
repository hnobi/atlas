-- One share or fund, whatever a source calls it. The code is the ID that the Atlas files use.
create table instrument (
  organisation_id uuid not null references organisation,
  id bigint generated always as identity primary key,
  code text not null,
  unique (organisation_id, id)
);
create unique index instrument_by_code on instrument (organisation_id, lower(code));

-- Everything known about it at one time. A change is one more version, and the latest confirmed one applies.
create table instrument_version (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  instrument_id bigint not null,
  version integer not null check (version > 0),
  name text not null,
  asset_class text not null check (asset_class in ('EQUITY', 'ETF')),
  issuer text not null,
  country text,
  proposed_by text not null,
  proposed_at timestamptz not null default now(),
  unique (instrument_id, version),
  unique (organisation_id, id),
  unique (organisation_id, id, proposed_by),
  foreign key (organisation_id, instrument_id) references instrument (organisation_id, id)
);
create index instrument_version_by_person on instrument_version (organisation_id, proposed_by, proposed_at);

create table listing (
  organisation_id uuid not null,
  instrument_version_id bigint not null,
  venue text not null,
  currency text not null,
  price_unit text not null,
  is_primary boolean not null,
  primary key (instrument_version_id, venue),
  foreign key (organisation_id, instrument_version_id) references instrument_version (organisation_id, id)
);
create unique index listing_primary on listing (instrument_version_id) where is_primary;

create table identifier (
  organisation_id uuid not null,
  instrument_version_id bigint not null,
  position integer not null,
  scheme text not null check (scheme in ('ISIN', 'TICKER', 'FIGI', 'SOURCE_CODE')),
  value text not null,
  venue text,
  source text, -- As its mappings name it.
  valid_from date not null,
  valid_to date check (valid_to >= valid_from), -- The last day, which still counts.
  primary key (instrument_version_id, position),
  check (scheme <> 'TICKER' or venue is not null),
  check (scheme <> 'ISIN' or venue is null),
  check ((scheme = 'SOURCE_CODE') = (source is not null)),
  foreign key (organisation_id, instrument_version_id) references instrument_version (organisation_id, id),
  foreign key (instrument_version_id, venue) references listing (instrument_version_id, venue)
);

-- Another person has compared it with evidence.
create table instrument_confirmation (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  instrument_version_id bigint not null unique,
  proposed_by text not null,
  confirmed_by text not null,
  evidence text not null,
  confirmed_at timestamptz not null default now(),
  check (lower(confirmed_by) <> lower(proposed_by)),
  foreign key (organisation_id, instrument_version_id, proposed_by)
    references instrument_version (organisation_id, id, proposed_by)
);

-- A stored export can be read again after a mapping or an instrument has changed. The latest reading counts.
alter table lineage drop constraint lineage_pkey;
alter table lineage add column id bigint generated always as identity primary key;
alter table lineage add unique (organisation_id, id);
-- The last confirmation that it knew. With it the same export is always read in the same way.
alter table lineage add column instruments_as_of bigint not null default 0;
create index lineage_by_file on lineage (raw_file_id, id desc);

create table lineage_instrument (
  organisation_id uuid not null,
  lineage_id bigint not null,
  instrument_version_id bigint not null,
  primary key (lineage_id, instrument_version_id),
  foreign key (organisation_id, lineage_id) references lineage (organisation_id, id),
  foreign key (organisation_id, instrument_version_id) references instrument_version (organisation_id, id)
);

-- A name that led to no instrument or to several, as the export has it.
create table lineage_unresolved (
  organisation_id uuid not null,
  lineage_id bigint not null,
  position integer not null,
  row_number integer not null,
  scheme text not null,
  value text not null,
  venue text,
  source text,
  day date not null,
  several boolean not null,
  primary key (lineage_id, position),
  foreign key (organisation_id, lineage_id) references lineage (organisation_id, id)
);

do $$
declare
  t text;
begin
  foreach t in array array['instrument', 'instrument_version', 'listing', 'identifier', 'instrument_confirmation',
      'lineage_instrument', 'lineage_unresolved'] loop
    execute format('create trigger append_only before update or delete on %I '
      'for each row execute function refuse_change()', t);
    execute format('create trigger append_only_truncate before truncate on %I '
      'for each statement execute function refuse_change()', t);
  end loop;
end
$$;

-- A file waits because nobody has said which instrument it means.
alter table incident drop constraint incident_kind_check;
alter table incident add constraint incident_kind_check
  check (kind in ('MISSING_INPUT', 'REFUSED_INPUT', 'INBOX_UNAVAILABLE', 'CALENDAR_ENDING', 'CALCULATION_LATE',
    'CALCULATION_FAILED', 'RUN_BLOCKED', 'RUN_INVALID', 'IMPORT_REFUSED', 'RULES_REPLACED', 'OPENING_SUPERSEDED',
    'IMPORT_WAITING', 'RATE_MISSING', 'RATE_REPLACED', 'INSTRUMENT_UNKNOWN'));
