package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import atlas.adapters.JobStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** C1. Stored runs on a real PostgreSQL, driven through the command line. Each test has its own database. */
class StoredRunsIT extends BatchSetTestBase {
  private static final String IMAGE =
      "postgres:17-alpine@sha256:84962f84a57fd2e6333de040999ad81cb6497e10bbf428579955fec06c5db325";
  private static final String ORGANISATION = "Example organisation";
  private static final String BOOK = "Training mandate";

  @SuppressWarnings("resource") // Testcontainers removes it when the JVM exits.
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"));

  @TempDir Path nextDay;
  private Map<String, String> environment;

  @BeforeAll
  static void startPostgres() {
    POSTGRES.start();
  }

  @BeforeEach
  void prepare() throws Exception {
    String name = "t" + UUID.randomUUID().toString().replace("-", "");
    try (Connection c = POSTGRES.createConnection(""); Statement s = c.createStatement()) {
      s.execute("create database " + name);
    }
    environment = Map.of(
        "ATLAS_DB_URL", POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + name),
        "ATLAS_DB_USER", POSTGRES.getUsername(),
        "ATLAS_DB_PASSWORD", POSTGRES.getPassword());
    assertEquals(0, atlas("migrate").exit());
    assertEquals(0, atlas("register", ORGANISATION, BOOK).exit());
    try (Stream<Path> files = Files.list(EXAMPLES.resolve("batches-next-day"))) {
      for (Path f : files.toList()) {
        Files.copy(f, nextDay.resolve(f.getFileName()));
      }
    }
  }

  private Outcome atlas(String... args) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    int exit = Main.run(args, environment, new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
    String text = out.toString(StandardCharsets.UTF_8);
    assertNotEquals(3, exit, () -> err.toString(StandardCharsets.UTF_8));
    return new Outcome(exit, JSON.readTree(text), text);
  }

  private JsonNode submitted(Path folder) throws IOException {
    Outcome r = atlas("submit", folder.resolve("manifest.json").toString());
    assertEquals(0, r.exit(), r.text());
    return r.json();
  }

  private String submit(Path folder) throws IOException {
    return submitted(folder).get("run_id").asText();
  }

  private JsonNode historyOf(String run) throws IOException {
    for (JsonNode r : atlas("history", ORGANISATION, BOOK).json().get("runs")) {
      if (r.get("run_id").asText().equals(run)) {
        return r;
      }
    }
    throw new AssertionError(run);
  }

  private long count(String table) throws SQLException {
    try (Connection c = Database.from(environment).open(); Statement s = c.createStatement();
        ResultSet r = s.executeQuery("select count(*) from " + table)) {
      r.next();
      return r.getLong(1);
    }
  }

  private void sql(String statement) throws SQLException {
    try (Connection c = Database.from(environment).open(); Statement s = c.createStatement()) {
      s.execute(statement);
    }
  }

  /** The C1 demonstration: re-run after a correction and prove the old result unchanged. */
  @Test
  void aCorrectionCreatesANewRunAndLeavesTheOldOneUntouched() throws Exception {
    String day1 = submit(dir);
    String day2 = submit(nextDay);
    assertEquals(2, atlas("work").json().get("completed").size());
    String day1Report = atlas("show", day1).text();
    String day2Report = atlas("show", day2).text();
    assertEquals("READY_FOR_REVIEW", JSON.readTree(day1Report).get("status").asText());
    assertEquals("VERIFIED", JSON.readTree(day2Report).get("inputs").get("opening_book").asText());
    assertFalse(historyOf(day2).get("opening_superseded").asBoolean());

    replace("prices-closing.csv", "243.36", "243.40");
    JsonNode correction = submitted(dir);
    String corrected = correction.get("run_id").asText();
    assertEquals(2, correction.get("revision").asInt());
    assertEquals(day1, correction.get("supersedes").asText());
    atlas("work");

    assertNotEquals(day1Report, atlas("show", corrected).text());
    assertEquals(day1Report, atlas("show", day1).text());
    assertEquals(0, atlas("recheck", day1).exit(), "recalculating the old run gives the old figures");
    assertEquals(corrected, historyOf(day1).get("superseded_by").asText());

    // Day two opened from the superseded run. Its report stands, but it is flagged and must be rerun.
    assertTrue(historyOf(day2).get("opening_superseded").asBoolean());
    assertEquals(day2Report, atlas("show", day2).text());
    assertEquals(0, atlas("recheck", day2).exit());
    String day2Again = submit(nextDay);
    assertNotEquals(day2, day2Again);
    atlas("work");
    Outcome rerun = atlas("show", day2Again);
    assertEquals(1, rerun.exit());
    assertEquals("PRICE", rerun.json().get("exceptions").get(0).get("item").asText());
    assertEquals("243.40", rerun.json().get("exceptions").get(0).get("previous_close").asText());
  }

  @Test
  void storedReportsEqualTheOnesCalculatedFromFiles() throws Exception {
    String day1 = submit(dir);
    String day2 = submit(nextDay);
    atlas("work");
    JsonNode sessions = run("replay", dir.resolve("manifest.json").toString(),
        nextDay.resolve("manifest.json").toString()).json().get("sessions");
    assertEquals(sessions.get(0).get("report"), atlas("show", day1).json());
    assertEquals(sessions.get(1).get("report"), atlas("show", day2).json());
  }

  @Test
  void theSameInputsAlwaysReturnTheSameRun() throws Exception {
    JsonNode first = submitted(dir);
    assertTrue(first.get("created").asBoolean());
    editManifest(m -> { }); // Rewrites the JSON without its indentation.
    JsonNode second = submitted(dir);
    assertFalse(second.get("created").asBoolean());
    assertEquals(first.get("run_id"), second.get("run_id"));
    assertEquals(1, count("run"));
    assertEquals(1, count("job"));
  }

  @Test
  void refusedInputsAreNotStored() throws Exception {
    Outcome r = atlas("submit", EXAMPLES.resolve("batches-rejected").resolve("manifest.json").toString());
    assertEquals(2, r.exit());
    assertEquals(List.of("BASIS_MISMATCH", "UNSUPPORTED_ACTION"), r.codes());
    assertEquals(0, count("run"));
    assertEquals(0, count("source_file"));
  }

  @Test
  void anUnregisteredBookIsRefused() throws Exception {
    editPolicy(p -> p.put("book", "Typo"));
    editManifest(m -> {
      m.put("book", "Typo");
      m.get("batches").forEach(b -> ((ObjectNode) b).put("book", "Typo"));
    });
    assertEquals(2, atlas("submit", dir.resolve("manifest.json").toString()).exit());
    assertEquals(0, count("run"));
  }

  @Test
  void aRunThatFailsInReplayIsStoredAsInvalidAndHoldsUpTheNext() throws Exception {
    replace("activity.csv", ",10,242,1,", ",-101,242,1,");
    String oversold = submit(dir);
    String day2 = submit(nextDay);
    atlas("work");
    Outcome r = atlas("show", oversold);
    assertEquals(2, r.exit());
    assertEquals("INVALID", r.json().get("status").asText());
    assertEquals("INVALID", historyOf(oversold).get("data_state").asText());
    assertEquals("NOT_VERIFIED", atlas("show", day2).json().get("exceptions").get(0).get("reason").asText());
    assertEquals(0, atlas("recheck", oversold).exit());
  }

  @Test
  void theDatabaseItselfRefusesToChangeHistory() throws Exception {
    submit(dir);
    atlas("work");
    for (String table : List.of("source_file", "run", "run_input", "run_result", "holding_result")) {
      assertTrue(count(table) > 0, table);
      String column = table.equals("source_file") ? "sha256" : table.equals("run") ? "id" : "run_id";
      assertThrows(SQLException.class, () -> sql("update " + table + " set " + column + " = " + column), table);
      assertThrows(SQLException.class, () -> sql("delete from " + table), table);
      assertThrows(SQLException.class, () -> sql("truncate " + table + " cascade"), table);
    }
  }

  @Test
  void aStoredFileMustMatchItsDigest() {
    assertThrows(SQLException.class, () -> sql("insert into source_file (organisation_id, sha256, content) "
        + "select id, repeat('0', 64), 'x'::bytea from organisation"));
  }

  @Test
  void aRunCannotReferToAnotherOrganisationsBook() throws Exception {
    submit(dir);
    atlas("register", "Other organisation", BOOK);
    assertThrows(SQLException.class, () -> sql("insert into job (organisation_id, run_id) "
        + "select o.id, r.id from organisation o, run r where o.name = 'Other organisation'"));
    assertEquals(0, atlas("history", "Other organisation", BOOK).json().get("runs").size());
  }

  @Test
  void aSessionWaitsForTheOneItOpensFrom() throws Exception {
    String day1 = submit(dir);
    submit(nextDay);
    JobStore jobs = new JobStore(Database.from(environment), Duration.ofMinutes(5));
    assertEquals(day1, jobs.claim("a").orElseThrow().runId().toString());
    assertTrue(jobs.claim("b").isEmpty(), "day two must not be calculated before day one is known");
  }

  /** A worker that lost its lease may still be running. Its late result must not be stored. */
  @Test
  void onlyTheCurrentLeaseCanStoreAResult() throws Exception {
    String run = submit(dir);
    JobStore jobs = new JobStore(Database.from(environment), Duration.ofMinutes(5));
    JobStore.Claim slow = jobs.claim("slow").orElseThrow();
    sql("update job set lease_until = now() - interval '1 second'");
    assertEquals(run, atlas("work").json().get("completed").get(0).get("run_id").asText());
    assertFalse(jobs.complete(slow, connection -> {
      throw new AssertionError("must not write");
    }));
    assertEquals(1, count("run_result"));
  }

  @Test
  void repeatedCrashesStopBeingRetried() throws Exception {
    submit(dir);
    JobStore jobs = new JobStore(Database.from(environment), Duration.ofMinutes(5));
    for (int i = 0; i < JobStore.MAX_ATTEMPTS; i++) {
      assertTrue(jobs.claim("crashes").isPresent());
      sql("update job set lease_until = now() - interval '1 second'");
    }
    assertTrue(jobs.claim("next").isEmpty());
    assertEquals("FAILED", atlas("history", ORGANISATION, BOOK).json().get("runs").get(0).get("job_state").asText());
  }

  @Test
  void migratingAndRegisteringTwiceIsHarmless() throws Exception {
    assertEquals(0, atlas("migrate").exit());
    assertEquals(0, atlas("register", ORGANISATION, BOOK).exit());
    assertEquals(1, count("book"));
  }

  @Test
  void anUnknownRunIsRefused() throws Exception {
    assertEquals(2, atlas("show", UUID.randomUUID().toString()).exit());
    assertEquals(2, atlas("show", "not-a-run").exit());
    submitted(dir);
    assertEquals(2, atlas("show", atlas("history", ORGANISATION, BOOK).json().get("runs").get(0)
        .get("run_id").asText()).exit(), "not calculated yet");
  }
}
