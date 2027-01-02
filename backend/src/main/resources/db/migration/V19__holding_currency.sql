-- A share can be priced in another currency than the dollar. The price is for one share in that currency, never in
-- pence. Methods 1 and 2 keep the column that names the dollar, and a later method leaves it empty.
alter table holding_result alter column closing_price_usd drop not null;
alter table holding_result add column currency text check (currency ~ '^[A-Z]{3}$');
alter table holding_result add column closing_price numeric;
alter table holding_result add constraint holding_result_price check (
  (currency is null) = (closing_price is null) and (closing_price is null) <> (closing_price_usd is null));
