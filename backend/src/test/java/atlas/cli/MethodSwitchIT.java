package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import atlas.application.BatchSession;
import atlas.application.Method;
import atlas.application.Methods;
import atlas.application.RefusedException;
import atlas.application.RunService;
import atlas.application.ScheduleService;
import atlas.domain.CloseResult;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Mandate;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The release of method 2: a book uses it from a session on, and past sessions can be checked first. */
class MethodSwitchIT extends DatabaseTestBase {
  private static final Instant DUE = Instant.parse("2025-01-07T03:00:00Z");

  @TempDir Path inbox;

  // --- From which session on ---

  @Test
  void aBookKeepsMethodOneUntilItIsChanged() throws Exception {
    submit(dir);
    assertEquals(List.of("2025-01-03 1 1"), runs());
    assertEquals(0, count("book_method"));
  }

  @Test
  void theFirstSessionOfMethodTwoOpensFromTheLastOfMethodOne() throws Exception {
    useMethodTwo("2025-01-06");
    String friday = submit(dir);
    String monday = submit(nextDay);
    atlas("work");
    assertEquals(List.of("2025-01-03 1 1", "2025-01-06 1 2"), runs());
    JsonNode before = atlas("show", friday).json();
    JsonNode after = atlas("show", monday).json();
    assertEquals("VERIFIED", after.get("inputs").get("opening_book").asText());
    assertEquals(before.get("closing_gbp"), after.get("opening_gbp"));
    assertFalse(before.has("evidence"));
    assertTrue(after.has("evidence"));
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
  }

  /** Monday's files break a rule of method 2. If a correction of Friday brought that rule, Monday would be stuck. */
  @Test
  void aCorrectionOfAnOlderSessionKeepsItsRulesAndTrapsNothing() throws Exception {
    exportMondayEarly();
    submit(dir);
    submit(nextDay);
    atlas("work");
    useMethodTwo("2025-01-07");
    replace("prices-opening.csv", "243.85", "243.86");
    submit(dir);
    assertTrue(submitted(nextDay).get("created").asBoolean());
    atlas("work");
    assertEquals(List.of("2025-01-03 1 1", "2025-01-03 2 1", "2025-01-06 1 1", "2025-01-06 2 1"), runs());
    JsonNode last = atlas("history", ORGANISATION, BOOK).json().get("runs").get(3);
    assertFalse(last.get("opening_superseded").asBoolean());
    assertEquals("READY_FOR_REVIEW", last.get("data_state").asText());
  }

  /** How a past session gets the new rules: the start is moved to it and corrected files arrive. */
  @Test
  void aCorrectedFileAfterAnEarlierStartIsCalculatedWithMethodTwo() throws Exception {
    String first = submit(dir);
    atlas("work");
    useMethodTwo("2025-01-06");
    useMethodTwo("2025-01-03");
    assertFalse(submitted(dir).get("created").asBoolean(), "the same files find the same run");
    append("activity.csv", "custody,2025-01-03T11:00:00-05:00,3,FEE,,,,,-5.00");
    replace("control-cash.csv", "8579.00", "8574.00");
    String second = submit(dir);
    atlas("work");
    assertEquals(List.of("2025-01-03 1 1", "2025-01-03 2 2"), runs());
    assertEquals("-4.84", atlas("show", second).json().get("drivers_gbp").get("fees").asText());
    assertEquals("MATCHES", atlas("recheck", first).json().get("status").asText());
    assertEquals("MATCHES", atlas("recheck", second).json().get("status").asText());
  }

  @Test
  void theStartOnlyMovesToAnEarlierSessionOfTheCalendar() throws Exception {
    useMethodTwo("2025-01-06");
    useMethodTwo("2025-01-06");
    assertEquals(1, count("book_method"));
    for (List<String> wrong : List.of(List.of("2", "2025-01-07"), List.of("2", "2025-01-04"), List.of("2", "soon"),
        List.of("1", "2025-01-03"), List.of("3", "2025-01-03"), List.of("two", "2025-01-03"))) {
      Outcome refused = atlas("use-method", ORGANISATION, BOOK, wrong.get(0), wrong.get(1));
      assertEquals(2, refused.exit(), refused.text());
    }
    assertEquals(2, atlas("use-method", ORGANISATION, "Another book", "2", "2025-01-03").exit());
    assertEquals(1, count("book_method"));
    useMethodTwo("2025-01-03");
    assertEquals(2, count("book_method"));
  }

  @Test
  void aStartIsNeverChangedOrDeleted() throws Exception {
    useMethodTwo("2025-01-06");
    assertThrows(SQLException.class, () -> sql("update book_method set first_session = '2025-01-07'"));
    assertThrows(SQLException.class, () -> sql("delete from book_method"));
    assertThrows(SQLException.class, () -> sql("truncate book_method"));
  }

  /** Files are checked before the book is locked, so the start can change in between. */
  @Test
  void aRunIsNotStoredWithRulesItWasNotCheckedBy() throws Exception {
    Method one = Methods.RELEASED.choose(1);
    Method interrupted = new Method() {
      @Override
      public int number() {
        return 1;
      }

      @Override
      public Mandate policy(byte[] content) {
        return one.policy(content);
      }

      @Override
      public ValidationResult validate(SourceFile manifest, InputFiles files, boolean arriving) {
        ValidationResult set = one.validate(manifest, files, arriving);
        try {
          useMethodTwo("2025-01-03");
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
        return set;
      }

      @Override
      public CloseResult calculate(ValidationResult accepted) {
        return one.calculate(accepted);
      }

      @Override
      public ObjectNode report(BatchSession session) {
        return one.report(session);
      }
    };
    RunService runs = new RunService(
        Database.from(environment), new Methods(List.of(interrupted, Methods.RELEASED.choose(2))));
    RefusedException e = assertThrows(
        RefusedException.class, () -> runs.submit(dir.resolve("manifest.json"), d -> { }));
    assertEquals("METHOD_CHANGED", e.code());
    assertEquals(0, count("run"));
    assertEquals(2, historyOf(runs.submit(dir.resolve("manifest.json"), d -> { }).run().runId().toString())
        .get("method").asInt());
  }

  // --- The schedule ---

  /** Monday was imported under method 1 and waits for Friday. Then the book changes to rules that refuse it. */
  @Test
  void aWaitingImportThatTheNewRulesRefuseOpensAnIncidentAndStoresNoRun() throws Exception {
    exportMondayEarly();
    at(DUE).set(ORGANISATION, BOOK, SourceFile.read(EXAMPLES.resolve("batches/calendar.json")),
        LocalDate.parse("2025-01-03"), Duration.ofHours(6), inbox);
    deliver(nextDay, "monday", DUE.minusSeconds(3600));
    at(DUE).check();
    assertEquals(1, count("manifest"));
    useMethodTwo("2025-01-06");
    submit(dir);
    atlas("work");
    at(DUE.plusSeconds(60)).check();
    assertEquals(1, count("run"), "only Friday");
    assertEquals(1, count("incident where kind = 'IMPORT_REFUSED' and session = '2025-01-06' and resolved_at is null"));
  }

  @Test
  void theScheduleUsesTheMethodOfEachSession() throws Exception {
    at(DUE).set(ORGANISATION, BOOK, SourceFile.read(EXAMPLES.resolve("batches/calendar.json")),
        LocalDate.parse("2025-01-03"), Duration.ofHours(6), inbox);
    useMethodTwo("2025-01-06");
    deliver(dir, "friday", DUE.minusSeconds(3600));
    deliver(nextDay, "monday", DUE.minusSeconds(3600));
    at(DUE).check();
    assertEquals(List.of("2025-01-03 1 1", "2025-01-06 1 2"), runs());
  }

  // --- The check of past sessions ---

  @Test
  void theCheckNamesWhatMethodTwoWouldRefuseAndStoresNothing() throws Exception {
    exportMondayEarly();
    submit(dir);
    submit(nextDay);
    atlas("work");
    long[] before = {count("run"), count("run_result"), count("book_method"), count("source_file")};
    Outcome check = atlas("check-method", ORGANISATION, BOOK, "2");
    assertEquals(1, check.exit());
    assertEquals(List.of("DIFFERS", "2", "1", "0"), texts(check.json(), "status", "sessions_checked", "sessions_refused",
        "sessions_without_figures"));
    JsonNode friday = check.json().get("sessions").get(0);
    assertEquals(List.of("2025-01-03", "SAME"), texts(friday, "closing_session", "status"));
    JsonNode monday = check.json().get("sessions").get(1);
    assertEquals(List.of("2025-01-06", "REFUSED"), texts(monday, "closing_session", "status"));
    assertEquals(List.of("EXPORTED_TOO_EARLY", "control-cash.csv"), texts(monday.get("errors").get(0), "code", "file"));
    assertEquals(List.of(before[0], before[1], before[2], before[3]),
        List.of(count("run"), count("run_result"), count("book_method"), count("source_file")));
  }

  @Test
  void theCheckShowsAValuationThatNoLongerCounts() throws Exception {
    supplyValuation("2025-01-03,28485.16,805.84,-11.91,p1,ext");
    editBatch("valuation.csv", b -> b.put("producing_system", "Fabricated price file"));
    editPolicy(p -> p.put("version", "2"));
    assertEquals(0, atlas("register-policy", ORGANISATION, BOOK, dir.resolve("policy.json").toString()).exit());
    submit(dir);
    atlas("work");
    Outcome check = atlas("check-method", ORGANISATION, BOOK, "2");
    assertEquals(1, check.exit());
    assertEquals("[{\"field\":\"external_valuation\",\"before\":\"VERIFIED\",\"after\":\"UNVERIFIED\"}]",
        check.json().get("sessions").get(0).get("differences").toString());
  }

  /** An invalid run has nothing to compare, and one of method 2 has nothing to change to. */
  @Test
  void theCheckCoversTheCurrentRunsOfTheOlderMethod() throws Exception {
    submit(dir);
    replace("prices-opening.csv", "243.85", "243.86");
    submit(dir);
    atlas("work");
    useMethodTwo("2025-01-06");
    submit(nextDay);
    Outcome check = atlas("check-method", ORGANISATION, BOOK, "2");
    assertEquals(0, check.exit(), check.text());
    assertEquals(List.of("SAME", "1"), texts(check.json(), "status", "sessions_checked"));
    submit(changed(dir, "queued", "243.86", "243.87"));
    assertEquals(List.of("0", "1"), texts(atlas("check-method", ORGANISATION, BOOK, "2").json(), "sessions_checked",
        "sessions_without_figures"));
    assertEquals(2, atlas("check-method", ORGANISATION, BOOK, "1").exit());
  }

  // --- Without a database ---

  @Test
  void filesOutsideABookUseMethodOneUnlessToldOtherwise() throws Exception {
    String manifest = dir.resolve("manifest.json").toString();
    assertFalse(run("close", manifest).json().has("evidence"));
    assertTrue(run("close", "--method", "2", manifest).json().has("evidence"));
    JsonNode sessions = run("replay", "--method", "2", manifest, nextDay.resolve("manifest.json").toString()).json()
        .get("sessions");
    assertTrue(sessions.get(1).get("report").has("evidence"));
    exportFridayEarly();
    assertEquals(0, run("validate", manifest).exit());
    assertEquals(List.of("EXPORTED_TOO_EARLY"), run("validate", "--method", "2", "--preview", manifest).codes());
    assertEquals(2, run("close", "--method", "3", manifest).exit());
    assertEquals(2, run("close", "--method", "x", manifest).exit());
  }

  private List<String> runs() throws IOException {
    List<String> runs = new ArrayList<>();
    atlas("history", ORGANISATION, BOOK).json().get("runs").forEach(
        r -> runs.add(String.join(" ", texts(r, "closing_session", "revision", "method"))));
    return runs;
  }

  private static List<String> texts(JsonNode node, String... fields) {
    return Stream.of(fields).map(f -> node.get(f).asText()).toList();
  }

  /** The statement of cash was written a second before the close it describes. Only method 2 refuses that. */
  private void exportFridayEarly() throws IOException {
    editBatch("control-cash.csv", b -> b.put("exported_at", "2025-01-03T20:59:59Z"));
  }

  private void exportMondayEarly() throws IOException {
    ObjectNode manifest = (ObjectNode) JSON.readTree(nextDay.resolve("manifest.json").toFile());
    batch(manifest, "control-cash.csv").put("exported_at", "2025-01-06T20:59:59Z");
    JSON.writeValue(nextDay.resolve("manifest.json").toFile(), manifest);
  }

  private ScheduleService at(Instant now) {
    return new ScheduleService(Database.from(environment), Clock.fixed(now, ZoneOffset.UTC));
  }

  private void deliver(Path set, String folder, Instant when) throws IOException {
    Path target = Files.createDirectory(inbox.resolve(folder));
    try (Stream<Path> files = Files.list(set)) {
      for (Path f : files.toList()) {
        Files.setLastModifiedTime(Files.copy(f, target.resolve(f.getFileName())), FileTime.from(when));
      }
    }
    Files.setLastModifiedTime(target, FileTime.from(when));
  }
}
