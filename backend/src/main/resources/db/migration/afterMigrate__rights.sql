-- Who may do what. This runs after every "atlas migrate", also when there was nothing to migrate, because the tables
-- of a new migration and those of a restored backup have no rights yet. It is one statement, so a running server
-- never sees a state in between.
--
-- atlas_app is what the server needs, and atlas_reader is for support. Neither can sign in. An administrator makes
-- accounts with a password and puts them into one of these. The tables belong to whoever migrates, and only that
-- account can take the protection of the history away.
do $$
declare
  wanted text;
begin
  foreach wanted in array array['atlas_app', 'atlas_reader'] loop
    if not exists (select from pg_roles where rolname = wanted) then
      begin
        execute format('create role %I nologin', wanted);
      exception
        when duplicate_object or unique_violation then
          null; -- Made in the meantime for another database of this server.
        when insufficient_privilege then
          raise warning 'Role % is missing. Let an administrator create it, then run atlas migrate again', wanted;
      end;
    end if;
  end loop;

  if exists (select from pg_roles where rolname = 'atlas_app') then
    revoke all on all tables in schema public from atlas_app;
    grant usage on schema public to atlas_app;
    grant select, insert on all tables in schema public to atlas_app;
    revoke all on flyway_schema_history from atlas_app;
    -- The only things that change. Everything else is history.
    grant update (state, attempts, fencing_token, lease_until, worker, available_at, last_error) on job to atlas_app;
    grant update (revision) on book to atlas_app;
    grant update (revoked_at) on book_grant to atlas_app;
    grant update (resolved_at, open_alert_at, resolved_alert_at) on incident to atlas_app;
    grant update (checked_at) on schedule_check to atlas_app;
    -- Drafts. A trigger refuses changes once they are confirmed.
    grant update (version, knowledge_cutoff, checked_sha256, manifest_id) on workspace to atlas_app;
    grant update (producing_system, export_id, exported_at, row_count, complete, complete_confirmed_by, removed_at)
      on raw_file_use to atlas_app;
  end if;

  if exists (select from pg_roles where rolname = 'atlas_reader') then
    grant usage on schema public to atlas_reader;
    grant select on all tables in schema public to atlas_reader;
  end if;
end
$$;
