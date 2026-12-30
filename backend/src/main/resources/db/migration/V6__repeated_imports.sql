-- Files that were replaced may turn out to be right. Importing them again is then a new import with its own
-- reason, and calculating it makes a new revision. Until files are replaced, repeating them changes nothing.
alter table manifest add column repeated boolean not null default false;
alter table manifest drop constraint manifest_book_id_sha256_key;
create unique index manifest_first on manifest (book_id, sha256) where not repeated;
create index manifest_by_digest on manifest (book_id, sha256);

-- Runs from before this column, and those from the command line, belong to the first import of the same files.
alter table run add column manifest_id uuid;
alter table run add foreign key (organisation_id, manifest_id) references manifest (organisation_id, id);
