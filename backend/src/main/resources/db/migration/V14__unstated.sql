-- A source often does not say that its file is complete. A person may confirm it then, and is named for it.
alter table raw_file_use add column complete_confirmed_by text;
alter table raw_file_use add constraint raw_file_use_one_says_complete
  check (complete_confirmed_by is null or not complete);
