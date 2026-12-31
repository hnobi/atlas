# 0019. Reach the hosted database at a private address, and wait for it

Status: accepted. Not deployed yet

## Context

Cloud Run has to reach Cloud SQL. Google offers a Java connector, a proxy beside the program, or a private address in a network. Passwords must not appear in Terraform's state, and the server must not be the owner of the tables.

## Decision

The database has only a private address, and Cloud Run joins its network directly. The PostgreSQL driver encrypts the connection and checks the certificate against the authority of this one instance. A new container's network can need a minute or more, so `ATLAS_DB_WAIT` lets the first connection wait. Later losses and wrong passwords are reported at once.

Terraform makes the passwords, writes them to Secret Manager and keeps no copy. A job creates the account of the server with the same SQL as the setup on a laptop.

There is no check from outside. Each one would wake the service, which then runs for 15 more minutes and never stops.

## Consequences

- No new library, and the database cannot be reached from the internet, also not by its administrator. Commands run as jobs.
- The certificate proves the instance, not its name.
- If the service cannot start, only its own log says so. If Google is down, nobody is told.

## Alternatives considered

- **Google's Java connector.** Good, but one more library in the server for something the driver can do.
- **Google's proxy beside Atlas.** One more container to update.
- **A public address with a list of allowed ones.** Cloud Run has no fixed address.

## Reconsider when

People need to be told of an outage within minutes. The service then has to stay up anyway, and a check from outside costs nothing more.
