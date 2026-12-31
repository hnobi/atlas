-- From which session on a book uses a newer calculation method. A book without a row uses method 1 for every session.
-- For a session, the highest method applies whose first session is not later. A correction of an older session is
-- therefore judged by the rules its files were made for, and does not trap the sessions after it.
create table book_method (
  organisation_id uuid not null,
  id bigint generated always as identity primary key,
  book_id uuid not null,
  method smallint not null check (method > 1),
  first_session date not null, -- The first closing session it applies to.
  recorded_at timestamptz not null default now(),
  foreign key (organisation_id, book_id) references book (organisation_id, id)
);
create index book_method_by_book on book_method (book_id, first_session);

create trigger append_only before update or delete on book_method
  for each row execute function refuse_change();
create trigger append_only_truncate before truncate on book_method
  for each statement execute function refuse_change();

-- The default of run.method stays. A release that relies on it has only method 1, so the value is true.
