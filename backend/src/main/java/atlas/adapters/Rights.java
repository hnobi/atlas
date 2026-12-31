package atlas.adapters;

import static atlas.adapters.Sql.one;

import java.sql.Connection;
import java.sql.SQLException;

/** What the account of this connection may do, compared with what the server needs. */
public enum Rights {
  /** The database has no tables. */
  NO_TABLES,
  /** It may not use all of them. */
  TOO_FEW,
  /** It may use all of them and cannot change history. */
  RESTRICTED,
  /** It could change history or remove its protection, as their owner can. */
  TOO_MANY;

  public static Rights of(Connection c) throws SQLException {
    // Read from the catalogue, because a name can only be looked up with a right to the schema.
    if (one(c, "select 1 from pg_class where relnamespace = to_regnamespace('public') and relname = 'run'", r -> true)
        .isEmpty()) {
      return NO_TABLES;
    }
    // The server changes single columns only, so a right to update a whole table is too much.
    return one(c, """
        select has_schema_privilege('public', 'create') or bool_or(pg_has_role(relowner, 'member')
            or has_table_privilege(oid, 'update, delete, truncate, trigger')) as too_many,
          not has_schema_privilege('public', 'usage')
            or bool_or(relname = 'job' and not has_column_privilege(oid, 'state', 'update'))
            or bool_or(relname <> 'flyway_schema_history' and not (has_table_privilege(oid, 'select')
              and has_table_privilege(oid, 'insert'))) as too_few
        from pg_class where relnamespace = to_regnamespace('public') and relkind in ('r', 'p')""",
        r -> r.getBoolean("too_many") ? TOO_MANY : r.getBoolean("too_few") ? TOO_FEW : RESTRICTED).orElseThrow();
  }
}
