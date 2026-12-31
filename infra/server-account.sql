-- The account that Atlas runs with. It is only a member of atlas_app, so it cannot change history. Run by the owner
-- after "atlas migrate", with psql and the variable "password". Running it again sets the password again.
select 'create role atlas_server' where not exists (select from pg_roles where rolname = 'atlas_server') \gexec
alter role atlas_server login password :'password';
grant atlas_app to atlas_server;
