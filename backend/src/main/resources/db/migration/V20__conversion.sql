-- What conversions between currencies gained or lost against the closing rate. Methods 1 and 2 have none and write no row.
alter table run_measure drop constraint run_measure_measure_check;
alter table run_measure add constraint run_measure_measure_check check (measure in ('OPENING', 'CLOSING', 'NET_FLOW',
  'PNL', 'MARKET', 'EXECUTION', 'INCOME', 'FEES', 'INTEREST', 'TAXES', 'CURRENCY', 'CONVERSION'));
