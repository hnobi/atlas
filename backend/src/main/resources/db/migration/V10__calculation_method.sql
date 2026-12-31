-- Which rules, calculation and report layout a run is judged by. Until now there was one set of them, method 1,
-- so that is what every stored and queued run has. The number is not an estimate: "atlas verify" recalculates
-- each run with method 1 and compares it with the stored report.
--
-- The default is for the release before this one, which does not know the column and has only method 1. It may
-- still be running, or be put back. Atlas itself always names the method. Drop the default with method 2.
alter table run add column method smallint not null default 1 check (method > 0);
