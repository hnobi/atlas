package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import atlas.adapters.Rights;
import atlas.adapters.http.Server;
import atlas.domain.InvalidInputException;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** What each database account may do. Every other test runs Atlas with the restricted account too. */
class RolesIT extends ApiTestBase {
  private static final String REFUSED = "42501"; // insufficient_privilege

  @Test
  void theServersAccountCannotTouchHistoryOrItsProtection() throws Exception {
    calculated(dir);
    as(environment, "grant update on run_result to atlas_app"); // PostgreSQL only warns, and grants nothing.
    for (String attempt : List.of(
        "update run_result set report = 'better'",
        "delete from run",
        "truncate run_result cascade",
        "alter table run_result disable trigger append_only",
        "drop trigger append_only on run_result",
        "drop table report_access",
        "create or replace function refuse_change() returns trigger language plpgsql as 'begin return new; end'",
        "create table elsewhere (id int)",
        "set session_replication_role = replica",
        "set role " + POSTGRES.getUsername(),
        "update book set name = 'Another'",
        "update book_grant set role = 'REVIEWER'",
        "update incident set kind = 'RUN_BLOCKED'",
        "delete from job",
        "insert into flyway_schema_history select * from flyway_schema_history",
        "delete from flyway_schema_history")) {
      SQLException e = assertThrows(SQLException.class, () -> as(environment, attempt), attempt);
      assertEquals(REFUSED, e.getSQLState(), attempt + ": " + e.getMessage());
    }
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
  }

  /** So that a table added later has to be thought about. */
  @Test
  void onlyTheseColumnsCanChange() throws Exception {
    assertEquals(List.of("book.revision", "book_grant.revoked_at",
        "incident.open_alert_at", "incident.resolved_alert_at", "incident.resolved_at",
        "job.attempts", "job.available_at", "job.fencing_token", "job.last_error", "job.lease_until", "job.state",
        "job.worker", "raw_file_use.complete", "raw_file_use.complete_confirmed_by", "raw_file_use.export_id", "raw_file_use.exported_at",
        "raw_file_use.producing_system", "raw_file_use.removed_at", "raw_file_use.row_count",
        "schedule_check.checked_at", "workspace.checked_sha256", "workspace.knowledge_cutoff", "workspace.manifest_id",
        "workspace.version"), list(environment, """
            select relname || '.' || attname from pg_class t join pg_attribute a on a.attrelid = t.oid
            where relnamespace = 'public'::regnamespace and relkind = 'r' and attnum > 0
              and has_column_privilege(t.oid, attnum, 'update')
            order by 1"""));
    assertEquals(List.of("flyway_schema_history"), list(environment, """
        select relname from pg_class where relnamespace = 'public'::regnamespace and relkind = 'r'
          and not (has_table_privilege(oid, 'select') and has_table_privilege(oid, 'insert'))"""));
  }

  @Test
  void supportMayReadAndNothingElse() throws Exception {
    assertEquals(List.of("t"), list(environment, "select bool_and(has_table_privilege('atlas_reader', oid, "
        + "'select') and not has_table_privilege('atlas_reader', oid, 'insert, update, delete, truncate, "
        + "trigger')) from pg_class where relnamespace = 'public'::regnamespace and relkind = 'r'"));
  }

  @Test
  void aHostedServerRefusesAnAccountThatCouldChangeHistory() throws Exception {
    String reason = "This database account could change stored results. Outside local, the server needs one that is only "
        + "a member of atlas_app";
    assertEquals(reason, refusal(hosted(owner())));
    // Not the owner, but given too much.
    for (String right : List.of("delete on run_result", "update on review_event", "trigger on run", "create on schema public")) {
      sql("grant " + right + " to atlas_app");
      assertEquals(reason, refusal(hosted(environment)), right);
      sql("revoke " + right + " from atlas_app");
    }
  }

  @Test
  void aDatabaseThatIsNotPreparedIsRefusedWithWhatToDo() throws Exception {
    sql("revoke usage on schema public from public, atlas_app");
    String again = "This database account may not use every table. Run atlas migrate as the owner of the database, and "
        + "make the account a member of atlas_app";
    assertEquals(again, refusal(hosted(environment)));
    sql("grant usage on schema public to public");
    for (String right : List.of("select on run", "insert on report_access", "update (state) on job")) {
      sql("revoke " + right + " from atlas_app");
      assertEquals(again, refusal(hosted(environment)), right);
      assertEquals(0, migrate().exit());
    }
    // A later migration adds a table without a word about rights.
    sql("create table added_later (id int)");
    assertEquals(again, refusal(hosted(environment)));
    assertEquals(0, migrate().exit());
    assertEquals(List.of("0"), list(environment, "select count(*)::text from added_later"));

    sql("drop schema public cascade; create schema public");
    assertEquals("This database has no tables yet. Run atlas migrate as its owner", refusal(hosted(environment)));
  }

  /** Going back to the release before moves visitors only. The database keeps what the next release added. */
  @Test
  void thisReleaseWorksWithTheDatabaseOfTheNextOne() throws Exception {
    String run = calculated(dir);
    for (int i = 0; i < 30; i++) { // So often that the driver has kept the query, with the columns of its answer.
      assertEquals(200, analyst.get(runPath(run)).status());
    }
    sql("alter table run add column added_later text; create table added_later (id int);"
        + " grant select, insert on added_later to atlas_app;"
        + " insert into flyway_schema_history (installed_rank, version, description, type, script, checksum,"
        + " installed_by, execution_time, success) select max(installed_rank) + 1, '999', 'the next release', 'SQL',"
        + " 'V999__the_next_release.sql', 1, 'atlas', 1, true from flyway_schema_history");

    // The server that was running all the time, as during a release.
    for (int i = 0; i < 30; i++) {
      Reply r = analyst.get(runPath(run));
      assertEquals(200, r.status(), () -> new String(r.body(), StandardCharsets.UTF_8));
    }
    try (Connection c = Database.from(environment).open()) {
      assertEquals(Rights.RESTRICTED, Rights.of(c)); // What a hosted server asks when it starts.
    }
    calculated(nextDay);
    JsonNode verified = atlas("verify").json();
    assertEquals("SOUND", verified.get("status").asText());
    assertEquals(2, verified.get("runs_recalculated").asInt());
    assertEquals(0, migrate().exit());
  }

  @Test
  void aMissingRightIsNamedInTheLogAndNotToTheUser() throws Exception {
    ListAppender<ILoggingEvent> log = new ListAppender<>();
    Logger logger = (Logger) LoggerFactory.getLogger(Database.class);
    log.start();
    logger.addAppender(log);
    try {
      sql("revoke insert on request_receipt from atlas_app");
      Reply r = operations.upload(key(), dir);
      refused(500, "INTERNAL_ERROR", r);
      assertFalse(new String(r.body(), StandardCharsets.UTF_8).contains("request_receipt"));
      String line = log.list.getFirst().getFormattedMessage();
      assertTrue(line.startsWith("permission denied for table request_receipt at atlas.adapters.BookStore.insertReceipt("),
          line);
    } finally {
      logger.detachAppender(log);
    }
  }

  /** As in a managed database, where the owner is no superuser and may not make roles. */
  @Test
  void anOwnerWhoMayNotMakeRolesIsToldWhatIsMissing() throws Exception {
    try (PostgreSQLContainer own = new PostgreSQLContainer(image())) {
      own.start();
      try (Connection c = own.createConnection(""); Statement s = c.createStatement()) {
        s.execute("create role firm_owner login password 'x'");
        s.execute("create database firm owner firm_owner");
      }
      Map<String, String> firm = new HashMap<>(Map.of(
          "ATLAS_DB_URL", own.getJdbcUrl().replace("/" + own.getDatabaseName(), "/firm"),
          "ATLAS_DB_USER", "firm_owner", "ATLAS_DB_PASSWORD", "x"));
      assertEquals(0, atlas(firm, "migrate").exit(), "the tables are made all the same");
      try (Connection c = own.createConnection(""); Statement s = c.createStatement()) {
        s.execute("create role atlas_app; create role atlas_reader; "
            + "create role firm_server login password 'y' in role atlas_app");
      }
      assertEquals(0, atlas(firm, "migrate").exit());
      firm.putAll(Map.of("ATLAS_DB_USER", "firm_server", "ATLAS_DB_PASSWORD", "y"));
      assertEquals(0, atlas(firm, "register", ORGANISATION, BOOK).exit());
      assertThrows(SQLException.class, () -> as(firm, "delete from book"));
    }
  }

  private Map<String, String> hosted(Map<String, String> account) {
    Map<String, String> settings = new HashMap<>(account);
    settings.putAll(Map.of("ATLAS_ENVIRONMENT", "test", "ATLAS_OIDC_ISSUER", "https://login.example.com",
        "ATLAS_OIDC_CLIENT_ID", "atlas", "ATLAS_OIDC_CLIENT_SECRET", "not-a-real-secret"));
    return settings;
  }

  private static String refusal(Map<String, String> settings) {
    return assertThrows(InvalidInputException.class, () -> Server.start(settings)).getMessage();
  }

  private static void as(Map<String, String> account, String statement) throws SQLException {
    try (Connection c = Database.from(account).open(); Statement s = c.createStatement()) {
      s.execute(statement);
    }
  }

  private static List<String> list(Map<String, String> account, String query) throws SQLException {
    List<String> found = new ArrayList<>();
    try (Connection c = Database.from(account).open(); Statement s = c.createStatement();
        ResultSet r = s.executeQuery(query)) {
      while (r.next()) {
        found.add(r.getString(1));
      }
    }
    return found;
  }
}
