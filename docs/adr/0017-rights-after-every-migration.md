# 0017. Give the server its own account, with rights set after every migration

Status: accepted

## Context

Triggers refuse to change or delete stored inputs and results. The account that owns the tables can remove those triggers, and the server used to be that account. The rights of another account must stay correct when a table is added, when a backup without rights is restored, and when the owner may not create roles, as in some managed databases.

## Decision

Two roles that cannot sign in carry the rights: `atlas_app` for the server and `atlas_reader` for support. An administrator creates the accounts with passwords and makes them members. `atlas migrate` sets the rights of both roles from the beginning each time it runs, in one statement, also when there was nothing to migrate. When it starts, the server compares what its account may do with what it needs. It refuses an account with too little. One with too much is refused outside `local` and gives a warning there.

## Consequences

- Someone who takes over the server can add rows but cannot change or remove history, or its protection.
- A new column that must change has to be named in the script. A test holds the complete list.
- No password appears in a migration.
- The two role names are shared by all databases of one PostgreSQL server.

## Alternatives considered

- **A repeatable migration.** Runs again only when its text changes, so a table added later or a restored backup would have no rights.
- **Default privileges.** Cover tables added later but not restored ones, and depend on which account creates the table.
- **Trusting the setup.** A server that runs as the owner by mistake would not be noticed.

## Reconsider when

Administration moves to its own service. Then the server no longer needs to add grants of access, policies and calendars.
