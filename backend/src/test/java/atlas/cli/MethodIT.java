package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.application.BatchSession;
import atlas.application.Method;
import atlas.application.MethodSwitch;
import atlas.application.Methods;
import atlas.application.RefusedException;
import atlas.application.RunService;
import atlas.domain.Close;
import atlas.domain.CloseResult;
import atlas.domain.InvalidInputException;
import atlas.domain.Policy;
import atlas.ingestion.CloseAssembler;
import atlas.ingestion.CloseInput;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Mandate;
import atlas.ingestion.Problem;
import atlas.ingestion.Problem.Code;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** F1. Stored runs keep the rules they were calculated with. */
class MethodIT extends DatabaseTestBase {
  private static final Method ONE = Methods.RELEASED.choose(1);

  /** Rules, figures and report all differ: it refuses a source, tightens the limit and adds a field. */
  private static final Method STRICTER = new Method() {
    @Override
    public int number() {
      return 3;
    }

    @Override
    public Mandate policy(byte[] content) {
      return ONE.policy(content);
    }

    @Override
    public ValidationResult validate(SourceFile manifest, InputFiles files, boolean arriving) {
      ValidationResult set = ONE.validate(manifest, files, arriving);
      InvalidInputException.require(set.batches().stream()
          .noneMatch(b -> b.manifest().exportId().equals("refused-by-three")), "Method 3 refuses this export");
      return set;
    }

    @Override
    public CloseResult calculate(ValidationResult accepted) {
      CloseInput input = CloseAssembler.assemble(accepted);
      Policy policy = new Policy(new BigDecimal("0.10"), input.policy().shocks());
      return Close.run(input.book(), input.control(), policy, input.external());
    }

    @Override
    public ObjectNode report(BatchSession session) {
      return ONE.report(session).put("method", 3);
    }
  };

  // --- A database written by the release before this one ---

  /** Runs of every outcome: published, replaced, clear, breached, blocked, invalid and still queued. */
  @Test
  void aDatabaseOfTheLastReleaseIsUpgradedAndEveryRunGivesTheSameBytes() throws Exception {
    useTheLastRelease();
    Map<String, String> before = contents();
    long runs = count("run");
    assertEquals(0, migrate().exit());
    assertUnchanged(before);
    assertEquals(runs, count("run where method = 1"));

    JsonNode verified = atlas("verify").json();
    assertEquals("SOUND", verified.get("status").asText());
    assertEquals(6, verified.get("runs_recalculated").asInt());
    for (String run : texts("select run_id::text from run_result")) {
      Outcome again = atlas("recheck", run);
      assertEquals("MATCHES", again.json().get("status").asText(), again.text());
    }
    for (JsonNode r : atlas("history", ORGANISATION, BOOK).json().get("runs")) {
      String received = texts("select to_char(received_at at time zone 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS') from source_file "
          + "where sha256 = '" + r.get("manifest_sha256").asText() + "'").getFirst();
      assertTrue(r.get("ingested_at").asText().startsWith(received), "the receipt of that day: " + r);
    }
    assertEquals(0, migrate().exit(), "a second time changes nothing");
    assertUnchanged(before);
  }

  @Test
  void aRunQueuedByTheLastReleaseIsCalculatedByItsOwnRules() throws Exception {
    useTheLastRelease();
    migrate();
    String queued = texts("select run_id::text from job where state = 'QUEUED'").getFirst();
    assertEquals("READY_FOR_REVIEW", upgraded().work("w").getFirst().dataState());
    JsonNode report = atlas("show", queued).json();
    assertFalse(report.has("method"));
    assertEquals("0.80", report.get("max_weight").asText());
    assertEquals("MATCHES", atlas("recheck", queued).json().get("status").asText());
  }

  @Test
  void theSameFilesFindTheRunThatTheLastReleaseMade() throws Exception {
    useTheLastRelease();
    migrate();
    long runs = count("run");
    JsonNode again = submitted(dir);
    assertFalse(again.get("created").asBoolean());
    assertEquals(1, again.get("revision").asInt());
    assertEquals(runs, count("run"));
  }

  /** The release before this one may still run while this one starts, and may be put back. */
  @Test
  void theLastReleaseCanStillStoreARun() throws Exception {
    submit(dir);
    sql("insert into run (organisation_id, id, book_id, opening_session, closing_session, revision, input_digest, "
        + "canonical_input, manifest_sha256, knowledge_cutoff, build_version, submitted_by) select organisation_id, "
        + "gen_random_uuid(), book_id, '2025-01-03', '2025-01-06', 1, 'older', canonical_input, manifest_sha256, "
        + "knowledge_cutoff, build_version, submitted_by from run");
    assertEquals(2, count("run where method = 1"));
  }

  @Test
  void aMethodIsFixedOnceStored() throws Exception {
    submit(dir);
    assertThrows(SQLException.class, () -> sql("update run set method = 2"));
    assertThrows(SQLException.class, () -> sql("alter table run disable trigger all; update run set method = 0"));
    assertEquals(1, count("run where method = 1"));
  }

  /** Keeps method 2 fixed. A change of any figure, rule or field of it fails here and needs a new method. */
  @Test
  void everyRunOfTheReleaseWithMethodTwoGivesTheSameBytes() throws Exception {
    use("v11-stored-runs.sql");
    Map<String, String> before = contents();
    assertEquals(0, migrate().exit());
    assertUnchanged(before);
    JsonNode verified = atlas("verify").json();
    assertEquals("SOUND", verified.get("status").asText());
    assertEquals(7, verified.get("runs_recalculated").asInt());
    assertEquals(List.of("1 READY_FOR_REVIEW 2", "2 BLOCKED 2", "2 INVALID 1", "2 READY_FOR_REVIEW 2"),
        texts("select method || ' ' || data_state || ' ' || count(*) from run join run_result on run_id = id "
            + "group by method, data_state order by 1"));
    for (String run : texts("select run_id::text from run_result")) {
      Outcome again = atlas("recheck", run);
      assertEquals("MATCHES", again.json().get("status").asText(), again.text());
    }
  }

  // --- After the rules changed ---

  @Test
  void changedRulesLeaveEarlierRunsAsTheyWere() throws Exception {
    String friday = submit(dir);
    atlas("work");
    String report = atlas("show", friday).text();
    RunService upgraded = upgraded("2025-01-06");
    String monday = upgraded.submit(nextDay.resolve("manifest.json"), d -> { }).run().runId().toString();
    assertEquals("READY_FOR_REVIEW", upgraded.work("w").getFirst().dataState());

    assertEquals(List.of(1, 3), upgraded.history(ORGANISATION, BOOK).stream().map(HistoryEntry::method).toList());
    JsonNode later = JSON.readTree(upgraded.result(UUID.fromString(monday)).report());
    assertEquals("0.10", later.get("max_weight").asText());
    assertEquals(3, later.get("method").asInt());
    assertEquals("VERIFIED", later.get("inputs").get("opening_book").asText(), "it opens from a run of method 1");
    assertEquals(report, atlas("show", friday).text());
    for (String run : List.of(friday, monday)) {
      assertTrue(upgraded.recheck(UUID.fromString(run)).matches(), run);
    }
    assertEquals(new RunService.Unconfirmed(List.of(), List.of()), upgraded.unconfirmed(finished()));
  }

  /** An older run that only new rules refuse stays valid. Files that arrive now are refused. */
  @Test
  void aNewRuleRefusesNewFilesAndNotOldRuns() throws Exception {
    editManifest(m -> ((ObjectNode) m.get("batches").get(0)).put("export_id", "refused-by-three"));
    String run = submit(dir);
    atlas("work");
    RunService upgraded = upgraded("2025-01-03");
    assertTrue(upgraded.recheck(UUID.fromString(run)).matches());
    assertTrue(upgraded.unconfirmed(finished()).different().isEmpty());
    assertThrows(InvalidInputException.class, () -> upgraded.submit(dir.resolve("manifest.json"), d -> { }));
    assertEquals(1, count("run"));
  }

  /** The same with the real rules of method 2: a statement of Friday that was written before Friday's close. */
  @Test
  void aRunWithAnEarlyStatementStaysValidAfterMethodTwo() throws Exception {
    editBatch("control-cash.csv", b -> b.put("exported_at", "2025-01-03T20:59:59Z"));
    String run = submit(dir);
    atlas("work");
    useMethodTwo("2025-01-03");
    RunService next = new RunService(Database.from(environment));
    assertTrue(next.recheck(UUID.fromString(run)).matches());
    assertEquals(new RunService.Unconfirmed(List.of(), List.of()), next.unconfirmed(finished()));
    ValidationResult refused = next.submit(dir.resolve("manifest.json"), d -> { }).refused();
    assertEquals(List.of(Code.EXPORTED_TOO_EARLY), refused.problems().stream().map(Problem::code).toList());
    assertEquals(1, count("run"));
  }

  @Test
  void sendingTheSameFilesAgainNeverAppliesNewRules() throws Exception {
    String friday = submit(dir);
    atlas("work");
    RunService.Submission again = upgraded("2025-01-03").submit(dir.resolve("manifest.json"), d -> { });
    assertFalse(again.created());
    assertEquals(friday, again.run().runId().toString());

    // Neither do those that a correction replaced: they must not come back as the newest revision.
    replace("prices-closing.csv", "243.36", "243.40");
    assertTrue(upgraded().submit(dir.resolve("manifest.json"), d -> { }).created());
    replace("prices-closing.csv", "243.40", "243.36");
    assertFalse(upgraded().submit(dir.resolve("manifest.json"), d -> { }).created());
    assertEquals(2, count("run"));
  }

  // --- A method this version does not have ---

  @Test
  void aRunOfAnUnknownMethodWaitsForAVersionThatHasIt() throws Exception {
    upgraded("2025-01-03").submit(dir.resolve("manifest.json"), d -> { });
    assertTrue(atlas("work").json().get("completed").isEmpty());
    assertEquals(1, count("job where state = 'QUEUED' and attempts = 0"));
    assertEquals(1, upgraded().work("w").size());
  }

  @Test
  void aRunOfAnUnknownMethodIsReadButNotRecalculated() throws Exception {
    RunService upgraded = upgraded("2025-01-03");
    UUID run = upgraded.submit(dir.resolve("manifest.json"), d -> { }).run().runId();
    upgraded.work("w");
    assertEquals(upgraded.result(run).report(), atlas("show", run.toString()).text());
    assertEquals(3, historyOf(run.toString()).get("method").asInt());

    Outcome refused = atlas("recheck", run.toString());
    assertEquals(2, refused.exit());
    assertTrue(refused.json().get("reason").asText().contains("method 3"), refused.text());
    Outcome verified = atlas("verify");
    assertEquals(1, verified.exit());
    assertEquals("INCOMPLETE", verified.json().get("status").asText());
    assertEquals(0, verified.json().get("runs_recalculated").asInt());
    assertEquals(run.toString(), verified.json().get("runs_of_unsupported_methods").get(0).asText());
    assertTrue(verified.json().get("runs_that_differ").isEmpty());
  }

  @Test
  void aRecheckComparesFiguresAndNotTheBuild() throws Exception {
    String run = submit(dir);
    atlas("work");
    sql("alter table run_result disable trigger all");
    sql("update run_result set report = replace(report, '\"build_version\" : \"', '\"build_version\" : \"older ')");
    assertEquals("MATCHES", atlas("recheck", run).json().get("status").asText());
    sql("update run_result set report = replace(report, '28485.16', '28485.17')");
    assertEquals("DIFFERS", atlas("recheck", run).json().get("status").asText());
  }

  @Test
  void eachMethodHasItsOwnNumber() {
    assertThrows(IllegalArgumentException.class, () -> new Methods(List.of(ONE, ONE)));
    assertThrows(IllegalArgumentException.class, () -> new Methods(List.of()));
    assertEquals(1, ONE.number());
  }

  /** A later release, with the book using its method 3 from a session on. */
  private RunService upgraded(String firstSession) {
    new MethodSwitch(Database.from(environment), upgraded()).use(ORGANISATION, BOOK, 3, LocalDate.parse(firstSession));
    return upgraded();
  }

  private RunService upgraded() {
    return new RunService(Database.from(environment), new Methods(List.of(ONE, STRICTER)));
  }

  private List<UUID> finished() throws SQLException {
    return texts("select run_id::text from run_result").stream().map(UUID::fromString).toList();
  }

  private void useTheLastRelease() throws Exception {
    use("v9-stored-runs.sql");
  }

  /** Points the test at a database that an earlier build made. How is in src/test/resources/upgrade/README.md. */
  private void use(String file) throws Exception {
    String name = "u" + UUID.randomUUID().toString().replace("-", "");
    String dump;
    try (var in = MethodIT.class.getResourceAsStream("/upgrade/" + file)) {
      dump = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    try (Connection c = POSTGRES.createConnection(""); Statement s = c.createStatement()) {
      s.execute("create database " + name);
    }
    Map<String, String> other = new HashMap<>(environment);
    other.compute("ATLAS_DB_URL", (k, url) -> url.substring(0, url.lastIndexOf('/') + 1) + name
        + (url.contains("?") ? url.substring(url.indexOf('?')) : ""));
    environment = other;
    sql(dump);
  }

  /** By table, because others had a column of the same name all along. */
  private static final Map<String, String> ADDED = Map.of(
      "job", " - '{kind,rate_collection_id,from_day,to_day,planned_at}'::text[]",
      "run_result", " - 'base_currency'",
      "holding_result", " - '{currency,closing_price}'::text[]");

  /** A digest of every table as text, without what later migrations added and Flyway's own table. */
  private Map<String, String> contents() throws SQLException {
    Map<String, String> digests = new TreeMap<>();
    for (String table : texts("select tablename from pg_tables where schemaname = 'public' "
        + "and tablename not in ('flyway_schema_history', 'book_method')")) {
      digests.put(table, texts("select coalesce(md5(string_agg(j, ',' order by j)), 'empty') from "
          + "(select (to_jsonb(t) - 'method'" + ADDED.getOrDefault(table, "") + ")::text as j from " + table
          + " t) x").getFirst());
    }
    return digests;
  }

  /** No stored input, result, review or report changes. A table that the upgrade adds has to be empty. */
  private void assertUnchanged(Map<String, String> before) throws SQLException {
    Map<String, String> expected = new TreeMap<>(before);
    Map<String, String> after = contents();
    after.keySet().forEach(table -> expected.putIfAbsent(table, "empty"));
    assertEquals(expected, after);
    assertEquals(0, count("job where kind <> 'CALCULATION' or num_nonnulls(rate_collection_id, from_day, to_day, "
        + "planned_at) > 0"), "every job that was there calculates a run");
    assertEquals(0, count("run_result where base_currency is not null"), "older runs keep cash and rates where they were");
    assertEquals(0, count("holding_result where closing_price_usd is null"), "and prices too");
  }
}
