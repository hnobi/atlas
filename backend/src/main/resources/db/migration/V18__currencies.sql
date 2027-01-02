-- FX policies are registered like policies and calendars.
alter table book_reference drop constraint book_reference_kind_check;
alter table book_reference add constraint book_reference_kind_check check (kind in ('POLICY', 'CALENDAR', 'FX_POLICY'));

-- The unrounded figures of a run in the base currency of its book. Reports only have them rounded. Runs from before this
-- table have none here, and "atlas verify" still recalculates those from their files.
create table run_measure (
  organisation_id uuid not null,
  run_id uuid not null references run_result,
  measure text not null check (measure in ('OPENING', 'CLOSING', 'NET_FLOW', 'PNL', 'MARKET', 'EXECUTION', 'INCOME',
    'FEES', 'INTEREST', 'TAXES', 'CURRENCY')),
  amount numeric not null,
  currency text not null check (currency ~ '^[A-Z]{3}$'),
  primary key (run_id, measure),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);

-- What the next session has to open with, for methods that know several currencies.
create table cash_result (
  organisation_id uuid not null,
  run_id uuid not null references run_result,
  currency text not null check (currency ~ '^[A-Z]{3}$'),
  amount numeric not null,
  primary key (run_id, currency),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);

-- Rates as quoted: units of the currency for one unit of the quote base.
create table fx_result (
  organisation_id uuid not null,
  run_id uuid not null references run_result,
  currency text not null check (currency ~ '^[A-Z]{3}$'),
  quote_base text not null check (quote_base ~ '^[A-Z]{3}$'),
  rate numeric not null check (rate > 0),
  primary key (run_id, currency),
  check (currency <> quote_base),
  foreign key (organisation_id, run_id) references run (organisation_id, id)
);

do $$
declare
  t text;
begin
  foreach t in array array['run_measure', 'cash_result', 'fx_result'] loop
    execute format('create trigger append_only before update or delete on %I '
      'for each row execute function refuse_change()', t);
    execute format('create trigger append_only_truncate before truncate on %I '
      'for each statement execute function refuse_change()', t);
  end loop;
end
$$;

-- Methods 1 and 2 keep cash and rates in the columns that name dollars, pounds and euros. A later method names its base
-- currency instead and uses the tables above.
alter table run_result add column base_currency text check (base_currency ~ '^[A-Z]{3}$');
alter table run_result drop constraint run_result_check2;
alter table run_result add constraint run_result_closing check (
  num_nulls(closing_cash_usd, closing_usd_per_eur, closing_gbp_per_eur)
    = case when data_state = 'INVALID' or base_currency is not null then 3 else 0 end
  and (data_state <> 'INVALID' or base_currency is null));
