package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Alerts;
import atlas.adapters.Database;
import atlas.application.ScheduleService;
import atlas.domain.InvalidInputException;
import atlas.ingestion.SourceFile;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** E1. Late data, alerts, and a database restored with the real scripts. */
class ScheduleIT extends DatabaseTestBase {
  /** The session of 3 January closes at 21:00 UTC, and its files are due six hours later. */
  private static final Instant DUE = Instant.parse("2025-01-04T03:00:00Z");
  private static final Instant NEXT_DUE = Instant.parse("2025-01-07T03:00:00Z");

  @TempDir Path inbox;
  @TempDir Path outside;

  @BeforeEach
  void schedule() {
    at(DUE).set(ORGANISATION, BOOK, SourceFile.read(EXAMPLES.resolve("batches/calendar.json")),
        LocalDate.parse("2025-01-03"), Duration.ofHours(6), inbox);
  }

  private ScheduleService at(Instant now) {
    return new ScheduleService(Database.from(environment), Clock.fixed(now, ZoneOffset.UTC));
  }

  /** Copies a set into the inbox as if it had arrived at that time. */
  private Path deliver(Path set, String folder, Instant when) throws Exception {
    Path target = Files.createDirectory(inbox.resolve(folder));
    try (Stream<Path> files = Files.list(set)) {
      for (Path f : files.toList()) {
        Files.setLastModifiedTime(Files.copy(f, target.resolve(f.getFileName())), FileTime.from(when));
      }
    }
    Files.setLastModifiedTime(target, FileTime.from(when));
    return target;
  }

  /** Open incidents except the one about the example calendar, which ends within two weeks of every test. */
  private List<String> open() throws SQLException {
    return rows("select kind || ' ' || case when run_id is null then subject else session::text end from incident "
        + "where resolved_at is null and kind <> 'CALENDAR_ENDING' order by 1");
  }

  private List<String> rows(String query) throws SQLException {
    List<String> rows = new ArrayList<>();
    try (Connection c = Database.from(environment).open(); Statement s = c.createStatement();
        ResultSet r = s.executeQuery(query)) {
      while (r.next()) {
        rows.add(r.getString(1));
      }
    }
    return rows;
  }

  /** The E1 demonstration, part one. */
  @Test
  void lateFilesOpenAnIncidentAndHoldBackLaterSessionsUntilTheyArrive() throws Exception {
    at(DUE.minusSeconds(1)).check();
    assertEquals(List.of(), open());
    at(DUE).check();
    at(DUE.plusSeconds(60)).check();
    assertEquals(List.of("MISSING_INPUT 2025-01-03"), open());

    // Monday's files are on time, but Monday opens from Friday.
    deliver(nextDay, "monday", NEXT_DUE.minusSeconds(3600));
    at(NEXT_DUE).check();
    assertEquals(List.of("MISSING_INPUT 2025-01-03"), open());
    assertEquals(1, count("manifest"));
    assertEquals(0, count("run"));

    Instant late = NEXT_DUE.plusSeconds(7200);
    deliver(dir, "friday-late", late);
    at(late.plusSeconds(59)).check();
    assertEquals(1, count("manifest"), "still being copied, perhaps");
    at(late.plusSeconds(60)).check();
    at(late.plusSeconds(90)).check();
    assertEquals(List.of(), open());
    assertEquals(2, count("run"));
    assertEquals(0, atlas("work").exit());
    JsonNode runs = atlas("history", ORGANISATION, BOOK).json().get("runs");
    assertEquals(runs.get(0).get("run_id"), runs.get(1).get("opened_from"));
    assertEquals("scheduled import", runs.get(1).get("submitted_by").asText());
    assertEquals("READY_FOR_REVIEW", runs.get(1).get("data_state").asText());
    assertEquals(List.of("2025-01-07 05:01:00"),
        rows("select resolved_at at time zone 'UTC' from incident where kind = 'MISSING_INPUT'"));
  }

  @Test
  void aFileThatNeverArrivesDoesNotHideTheOneAfterIt() throws Exception {
    at(NEXT_DUE).check();
    assertEquals(List.of("MISSING_INPUT 2025-01-03", "MISSING_INPUT 2025-01-06"), open());
  }

  /** Only a person can decide that replaced files were right, so an old folder never brings them back. */
  @Test
  void anOldFolderInTheInboxDoesNotUndoACorrection() throws Exception {
    deliver(dir, "first", DUE.minusSeconds(600));
    at(DUE).check();
    replace("prices-closing.csv", "243.36", "243.40");
    deliver(dir, "corrected", DUE);
    at(DUE.plusSeconds(60)).check();
    at(DUE.plusSeconds(90)).check();
    assertEquals(2, count("run"));
    assertEquals(2, count("manifest"));
  }

  /** Arriving later does not make a set newer. The cutoff says what it knows. */
  @Test
  void aSetWithAnEarlierCutoffDoesNotReplaceACorrection() throws Exception {
    replace("prices-closing.csv", "243.36", "243.40");
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T12:00:00Z"));
    deliver(dir, "corrected", DUE);
    at(DUE.plusSeconds(60)).check();
    copyAgain();
    deliver(dir, "original", DUE);
    at(DUE.plusSeconds(120)).check();
    at(DUE.plusSeconds(150)).check();
    assertEquals(2, count("manifest"), "it is kept, and a person may still calculate it");
    assertEquals(1, count("run"));
    assertEquals(List.of(), open());
  }

  @Test
  void aSetThatCanNoLongerBeCalculatedIsReportedUntilItIsReplaced() throws Exception {
    deliver(nextDay, "monday", DUE);
    at(DUE.plusSeconds(60)).check();
    editPolicy(p -> p.put("version", "2").put("recorded_at", "2025-01-04T07:00:00Z"));
    register();
    deliver(dir, "friday", DUE);
    at(DUE.plusSeconds(120)).check();
    assertEquals(0, atlas("work").exit());
    at(DUE.plusSeconds(120)).check();
    assertEquals(1, count("run"));
    assertEquals(1, open().size());
    assertTrue(open().getFirst().startsWith("IMPORT_REFUSED "), open().toString());
    assertEquals(1, atlas("status").exit());

    Files.copy(dir.resolve("policy.json"), nextDay.resolve("policy.json"), StandardCopyOption.REPLACE_EXISTING);
    ObjectNode manifest = (ObjectNode) JSON.readTree(nextDay.resolve("manifest.json").toFile());
    ((ObjectNode) manifest.get("policy")).put("sha256", sha256(Files.readAllBytes(dir.resolve("policy.json"))));
    JSON.writeValue(nextDay.resolve("manifest.json").toFile(), manifest);
    deliver(nextDay, "monday-again", DUE);
    at(DUE.plusSeconds(180)).check();
    assertEquals(0, atlas("work").exit());
    at(DUE.plusSeconds(180)).check();
    assertEquals(2, count("run"));
    assertEquals(List.of(), open());
  }

  @Test
  void aRunWhoseRulesWereReplacedIsReported() throws Exception {
    deliver(dir, "first", DUE);
    at(DUE.plusSeconds(60)).check();
    assertEquals(0, atlas("work").exit());
    editPolicy(p -> p.put("version", "2").put("recorded_at", "2025-01-04T07:00:00Z"));
    register();
    at(DUE.plusSeconds(90)).check();
    assertEquals(List.of("RULES_REPLACED 2025-01-03"), open());
    deliver(dir, "second", DUE);
    at(DUE.plusSeconds(120)).check();
    assertEquals(0, atlas("work").exit());
    at(DUE.plusSeconds(120)).check();
    assertEquals(List.of(), open());
  }

  @Test
  void aSetThatOpensFromARemovedSessionIsReported() throws Exception {
    deliver(dir, "friday", DUE);
    at(DUE.plusSeconds(60)).check();
    assertEquals(0, atlas("work").exit());
    deliver(thirdDay(), "tuesday", DUE);
    at(DUE.plusSeconds(120)).check();
    assertEquals(List.of(), open(), "it only waits for Monday");

    registerCalendar(withoutMonday());
    at(DUE.plusSeconds(180)).check();
    assertEquals(1, open().size(), open().toString());
    assertTrue(open().getFirst().startsWith("IMPORT_REFUSED "), open().toString());
    deliver(fridayToTuesday(), "tuesday-again", DUE);
    at(DUE.plusSeconds(240)).check();
    assertEquals(0, atlas("work").exit());
    at(DUE.plusSeconds(240)).check();
    assertEquals(2, count("run"));
    assertEquals(List.of(), open());
  }

  @Test
  void aScheduledImportOfARemovedSessionNeedsNobody() throws Exception {
    deliver(nextDay, "monday", DUE);
    at(DUE.plusSeconds(60)).check();
    registerCalendar(withoutMonday());
    deliver(dir, "friday", DUE);
    at(DUE.plusSeconds(120)).check();
    assertEquals(0, atlas("work").exit());
    at(NEXT_DUE.plusSeconds(60)).check();
    assertEquals(1, count("run"));
    assertEquals(List.of(), open());
  }

  @Test
  void theScheduleFollowsTheRegisteredCalendar() throws Exception {
    registerCalendar(withoutMonday());
    at(NEXT_DUE).check();
    assertEquals(List.of("MISSING_INPUT 2025-01-03"), open(), "6 January is no session now");

    Path added = made.resolve("added.json");
    Files.writeString(added, Files.readString(withoutMonday()).replace("example-2", "example-3")
        .replace("{\"date\":\"2025-01-10\"", "{\"date\":\"2025-01-09\",\"close\":\"16:00\"},{\"date\":\"2025-01-10\"")
        .replace(",\"2025-01-09\"]", "]"));
    registerCalendar(added);
    at(Instant.parse("2025-01-10T03:00:00Z")).check();
    assertTrue(open().contains("MISSING_INPUT 2025-01-09"), open().toString());
  }

  /** The schedule starts on 3 January, which turns out not to be a session. */
  @Test
  void theFirstSessionLeftIsCalculated() throws Exception {
    Path corrected = made.resolve("without-friday.json");
    Files.writeString(corrected, Files.readString(EXAMPLES.resolve("batches/calendar.json")).replaceAll("\\s", "")
        .replace("{\"date\":\"2025-01-03\",\"close\":\"16:00\"},", "")
        .replace("\"closures\":[", "\"closures\":[\"2025-01-03\",").replace("example-1", "example-2"));
    registerCalendar(corrected);
    Path set = changed(nextDay, "thursday-to-monday", "2025-01-03", "2025-01-02");
    Files.copy(corrected, set.resolve("calendar.json"), StandardCopyOption.REPLACE_EXISTING);
    pin(set, (ObjectNode) JSON.readTree(set.resolve("manifest.json").toFile()));
    deliver(set, "monday", DUE);
    at(DUE.plusSeconds(60)).check();
    assertEquals(1, count("run"));
  }

  /** Only the first of them can be calculated, so the others would be noise. */
  @Test
  void theFirstSessionAfterACorrectionIsReported() throws Exception {
    deliver(dir, "friday", DUE);
    deliver(nextDay, "monday", DUE);
    deliver(tuesday(), "tuesday", DUE);
    at(DUE.plusSeconds(60)).check();
    assertEquals(0, atlas("work").exit());
    at(DUE.plusSeconds(60)).check();
    assertEquals(List.of(), open());

    replace("prices-closing.csv", "243.36", "243.40");
    deliver(dir, "friday-again", DUE);
    at(DUE.plusSeconds(120)).check();
    assertEquals(0, atlas("work").exit());
    at(DUE.plusSeconds(120)).check();
    assertEquals(List.of("OPENING_SUPERSEDED 2025-01-06"), open());

    replaceInNextDay("prices-opening.csv", "243.36", "243.40");
    deliver(nextDay, "monday-again", DUE);
    at(DUE.plusSeconds(180)).check();
    assertEquals(0, atlas("work").exit());
    at(DUE.plusSeconds(180)).check();
    assertEquals(List.of("OPENING_SUPERSEDED 2025-01-07"), open());
  }

  /** Only Friday used the close that was corrected. Monday has to wait for it. */
  @Test
  void aSessionThatWaitsForReplacedRulesIsNotReportedAsWell() throws Exception {
    deliver(dir, "friday", DUE);
    deliver(nextDay, "monday", DUE);
    at(DUE.plusSeconds(60)).check();
    assertEquals(0, atlas("work").exit());
    Path corrected = made.resolve("early-close.json");
    String text = Files.readString(EXAMPLES.resolve("batches/calendar.json")).replaceAll("\\s", "");
    String early = text.replace("{\"date\":\"2025-01-02\",\"close\":\"16:00\"}", "{\"date\":\"2025-01-02\",\"close\":\"13:00\"}");
    assertFalse(early.equals(text));
    Files.writeString(corrected, early.replace("example-1", "example-2"));
    registerCalendar(corrected);
    at(DUE.plusSeconds(120)).check();
    assertEquals(List.of("RULES_REPLACED 2025-01-03"), open());
  }

  private void registerCalendar(Path file) throws IOException {
    assertEquals(0, atlas("register-calendar", ORGANISATION, BOOK, file.toString()).exit());
  }

  private void register() throws IOException {
    assertEquals(0, atlas("register-policy", ORGANISATION, BOOK, dir.resolve("policy.json").toString()).exit());
  }

  @Test
  void refusedSetsAndBrokenRunsNeedSomeoneUntilTheyAreCorrected() throws Exception {
    editBatch("activity.csv", b -> b.put("row_count", 99));
    Path refused = deliver(dir, "first try", DUE.minusSeconds(600));
    Files.createDirectory(inbox.resolve("empty"));
    Files.setLastModifiedTime(inbox.resolve("empty"), FileTime.from(DUE.minusSeconds(600)));
    at(DUE.minusSeconds(60)).check();
    assertEquals(2, open().size());
    assertEquals("REFUSED_INPUT empty", open().getFirst());
    assertFalse(open().get(1).contains("first try"), "an unusual name is not repeated");
    assertEquals(0, count("manifest"));

    Files.move(refused, outside.resolve("gone"));
    Files.delete(inbox.resolve("empty"));
    copyAgain();
    replace("control-cash.csv", "8579.00", "8578.00");
    deliver(dir, "second", DUE.minusSeconds(600));
    at(DUE).check();
    assertEquals(0, atlas("work").exit());
    at(DUE).check();
    assertEquals(List.of("RUN_BLOCKED 2025-01-03"), open());

    copyAgain();
    deliver(dir, "third", DUE);
    at(DUE.plusSeconds(60)).check();
    assertEquals(0, atlas("work").exit());
    at(DUE.plusSeconds(60)).check();
    assertEquals(List.of(), open());
    assertEquals(3, count("incident where kind <> 'CALENDAR_ENDING'"));
  }

  /** The files are read after the order is decided, and a set that turns out to be wrong does not stop the next. */
  @Test
  void setsThatWaitTogetherAreTakenInOrderAndOneBadOneIsSkipped() throws Exception {
    deliver(nextDay, "a-monday", DUE);
    deliver(dir, "z-friday", DUE);
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T09:00:00Z"));
    deliver(dir, "a-friday-corrected", DUE);
    replace("control-cash.csv", "8579.00", "8578.00");
    Files.writeString(dir.resolve("activity.csv"), "not what the manifest attests");
    deliver(dir, "b-broken", DUE);
    at(NEXT_DUE).check();
    assertEquals(List.of("REFUSED_INPUT b-broken"), open());
    assertEquals(3, count("manifest"));
    assertEquals(0, atlas("work").exit());
    at(NEXT_DUE.plusSeconds(60)).check();
    JsonNode runs = atlas("history", ORGANISATION, BOOK).json().get("runs");
    assertEquals(3, runs.size(), "the first Friday set is calculated before its correction");
    assertEquals(1, count("run where supersedes_id is not null"));
    assertEquals(1, count("run m join run f on f.id = m.previous_run_id where f.supersedes_id is not null"));
    assertEquals(List.of("REFUSED_INPUT b-broken"), open());
  }

  @Test
  void aSetForAnotherBookIsRefusedAndAMissingInboxIsNoticed() throws Exception {
    assertEquals(0, atlas("register", ORGANISATION, "Other").exit());
    at(DUE).set(ORGANISATION, "Other", SourceFile.read(EXAMPLES.resolve("batches/calendar.json")),
        LocalDate.parse("2025-01-10"), Duration.ofHours(6), inbox);
    deliver(dir, "friday", DUE.minusSeconds(600));
    at(DUE).check();
    assertEquals(List.of("REFUSED_INPUT friday"), open());
    assertEquals(1, count("manifest"));

    Files.move(inbox, outside.resolve("moved"));
    at(DUE).check();
    assertEquals(List.of("INBOX_UNAVAILABLE inbox", "INBOX_UNAVAILABLE inbox"), open());
    Files.move(outside.resolve("moved"), inbox);
  }

  /** Someone has to notice when the calendar runs out, because after that nothing is ever late. */
  @Test
  void aCalendarThatIsAboutToEndIsReported() throws Exception {
    String ending = "select subject from incident where kind = 'CALENDAR_ENDING' and resolved_at is null";
    at(Instant.parse("2024-12-26T00:00:00Z")).check();
    assertEquals(List.of(), rows(ending));
    at(Instant.parse("2024-12-28T00:00:00Z")).check();
    assertEquals(List.of("XNYS example-1"), rows(ending));
  }

  @Test
  void aCalculationThatNobodyStartsIsReported() throws Exception {
    submit(dir);
    Instant now = Instant.now();
    at(now.plusSeconds(14 * 60)).check();
    assertTrue(open().stream().noneMatch(i -> i.startsWith("CALCULATION_LATE")));
    at(now.plusSeconds(16 * 60)).check();
    assertTrue(open().contains("CALCULATION_LATE 2025-01-03"));
    assertEquals(0, atlas("work").exit());
    at(now.plusSeconds(16 * 60)).check();
    assertTrue(open().stream().noneMatch(i -> i.startsWith("CALCULATION_LATE")));
  }

  @Test
  void alertsAreSentAgainUntilTheyAreDeliveredAndSayNothingPrivate() throws Exception {
    List<JsonNode> received = Collections.synchronizedList(new ArrayList<>());
    AtomicInteger answer = new AtomicInteger(500);
    HttpServer receiver = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    receiver.createContext("/", exchange -> {
      received.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
      exchange.sendResponseHeaders(answer.get(), -1);
      exchange.close();
    });
    receiver.start();
    try {
      Alerts alerts = Alerts.from(
          Map.of("ATLAS_ALERT_URL", "http://127.0.0.1:" + receiver.getAddress().getPort() + "/secret"));
      at(DUE).check();
      at(DUE).announce(alerts);
      assertEquals(1, received.size(), "one failure is enough to stop for now");
      assertEquals(1, atlas("status").exit());
      assertEquals(2, atlas("status").json().get("unsent_alerts").asInt());

      answer.set(204);
      deliver(dir, "friday", DUE);
      at(DUE.plusSeconds(60)).check();
      received.clear();
      at(DUE).announce(alerts);
      at(DUE).announce(alerts);
      List<String> told = received.stream().filter(r -> r.get("kind").asText().equals("MISSING_INPUT"))
          .map(r -> r.get("state").asText() + " " + r.get("session").asText() + " " + r.get("at").asText()).toList();
      assertEquals(List.of("OPENED 2025-01-03 2025-01-04T03:00:00Z", "RESOLVED 2025-01-03 2025-01-04T03:01:00Z"),
          told);
      assertEquals(3, received.size());
      assertFalse(received.toString().contains(BOOK) || received.toString().contains(ORGANISATION));
      assertEquals(0, atlas("status").json().get("unsent_alerts").asInt());
    } finally {
      receiver.stop(0);
    }
    for (String bad : List.of("http://example.com/", "ftp://localhost/", "https:", "a b")) {
      assertThrows(InvalidInputException.class, () -> Alerts.from(Map.of("ATLAS_ALERT_URL", bad)), bad);
    }
  }

  @Test
  void statusSaysWhenTheScheduleItselfHasStopped() throws Exception {
    at(Instant.now()).check();
    assertFalse(atlas("status").json().get("schedule_stalled").asBoolean());
    at(Instant.now().minusSeconds(301)).check();
    assertTrue(atlas("status").json().get("schedule_stalled").asBoolean());
    assertEquals(0, atlas("unschedule", ORGANISATION, BOOK).exit());
    assertEquals(List.of(), open());
    assertEquals(1, atlas("status").exit(), "the end of the incidents has not been announced");
    assertEquals(0, atlas("check").exit());
    assertEquals(0, atlas("status").exit());
    assertEquals("HEALTHY", atlas("status").json().get("status").asText());
  }

  @Test
  void scheduleSettingsAreCheckedAndIncidentsAreKept() throws Exception {
    String calendar = EXAMPLES.resolve("batches/calendar.json").toString();
    String folder = inbox.toString();
    assertEquals(0, atlas("schedule", ORGANISATION, BOOK, calendar, "2025-01-06", "PT2H", folder).exit());
    for (List<String> bad : List.of(List.of("2025-01-09", "PT2H", folder), List.of("2025-01-06", "PT0S", folder),
        List.of("2025-01-06", "P8D", folder), List.of("2025-01-06", "2h", folder),
        List.of("2025-01-06", "PT2H", folder + "/none"))) {
      assertEquals(2, atlas("schedule", ORGANISATION, BOOK, calendar, bad.get(0), bad.get(1), bad.get(2)).exit(),
          bad.toString());
    }
    at(NEXT_DUE).check();
    assertEquals(List.of("MISSING_INPUT 2025-01-06"), open());
    assertThrows(SQLException.class, () -> sql("delete from incident"));
    assertThrows(SQLException.class, () -> sql("update incident set session = '2025-01-07'"
        + ", subject = 'x'"));
    assertThrows(SQLException.class, () -> sql("update schedule set deadline_minutes = 9"));
  }

  private int script(String name, String... args) throws Exception {
    List<String> command = new ArrayList<>(List.of("../infra/" + name));
    command.addAll(List.of(args));
    ProcessBuilder b = new ProcessBuilder(command).redirectErrorStream(true)
        .redirectOutput(outside.resolve("output").toFile());
    b.environment().putAll(environment);
    b.environment().put("ATLAS_DB_CONTAINER", POSTGRES.getContainerId());
    b.environment().put("ATLAS_JAR", "target/atlas.jar");
    b.environment().put("JAVA_HOME", System.getProperty("java.home"));
    return b.start().waitFor();
  }

  /** The E1 demonstration, part two. */
  @Test
  void aBackupIsRestoredBesideTheOriginalAndItsRunsAreReplayed() throws Exception {
    String first = submit(dir);
    submit(nextDay);
    assertEquals(0, atlas("work").exit());
    String report = atlas("show", first).text();
    String url = environment.get("ATLAS_DB_URL");
    String original = url.substring(url.lastIndexOf('/') + 1).replaceAll("\\?.*", "");
    String backup = outside.resolve("atlas.dump").toString();
    assertEquals(0, script("backup.sh", backup, original), () -> read("output"));
    assertEquals("rw-------",
        PosixFilePermissions.toString(Files.getPosixFilePermissions(Path.of(backup))));
    assertEquals(2, script("backup.sh", backup, original), "an existing backup is never replaced");

    replace("prices-closing.csv", "243.36", "243.40");
    submit(dir); // After the backup, so the restored copy must not have it.
    String copy = original + "_restored";
    assertEquals(0, script("restore.sh", backup, copy), () -> read("output"));
    assertTrue(read("output").contains("\"status\" : \"SOUND\""), read("output"));
    assertTrue(read("output").contains("\"runs_recalculated\" : 2"), read("output"));
    assertTrue(script("restore.sh", backup, copy) != 0, "an existing database is never overwritten");
    assertEquals(2, script("restore.sh", backup, "x; drop"));

    assertEquals(3, count("run"));
    Map<String, String> before = environment;
    environment = new HashMap<>(before);
    environment.put("ATLAS_DB_URL", url.replace(original, copy));
    assertEquals(2, count("run"));
    assertEquals(report, atlas("show", first).text());
    copyAgain();
    JsonNode replayed = submitted(dir);
    assertEquals(first, replayed.get("run_id").asText());
    assertFalse(replayed.get("created").asBoolean());
    assertThrows(SQLException.class, () -> sql("delete from run_result"), "the protection is restored too");

    sql("alter table run_result disable trigger user");
    sql("update run_result set report = replace(report, '28485.16', '28485.17') where run_id = '" + first + "'");
    Outcome damaged = atlas("verify");
    assertEquals(1, damaged.exit());
    assertEquals(first, damaged.json().get("runs_that_differ").get(0).asText());

    environment = before;
    Files.write(Path.of(backup), new byte[] {0}, StandardOpenOption.APPEND);
    assertEquals(1, script("restore.sh", backup, copy + "2"));
    assertTrue(read("output").contains("does not match its checksum"));
  }

  private String read(String file) {
    try {
      return Files.readString(outside.resolve(file));
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }
}
