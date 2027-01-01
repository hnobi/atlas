package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import atlas.adapters.RateStore;
import atlas.adapters.http.Server;
import atlas.adapters.sources.RateSource;
import atlas.application.RateService;
import atlas.application.RateService.Processed;
import atlas.application.ScheduleService;
import atlas.ingestion.SourceFile;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** G7. Rates from recorded answers of the European Central Bank. Nothing here contacts it. */
class RatesIT extends ApiTestBase {
  /** Friday 3 January 2025, 16:20 in Frankfurt. */
  private static final Instant FRIDAY = Instant.parse("2025-01-03T15:20:00Z");
  private static final Instant MONDAY = Instant.parse("2025-01-06T15:20:00Z");

  @TempDir Path inbox;
  private final Bank bank = new Bank();
  private String recorded;

  /** Answers with the recorded rows of the days that were asked for, and with nothing at all if there are none. */
  private final class Bank implements RateSource {
    private final List<String> asked = new ArrayList<>();
    private String content;
    private String down;

    @Override
    public synchronized Answer fetch(List<String> currencies, LocalDate from, LocalDate to) throws IOException {
      asked.add(from + " " + to);
      if (down != null) {
        throw new IOException(down);
      }
      String header = content.lines().findFirst().orElseThrow() + "\n";
      String rows = content.lines().skip(1).filter(l -> {
        LocalDate day = LocalDate.parse(l.split(",")[6]);
        return !day.isBefore(from) && !day.isAfter(to);
      }).map(l -> l + "\n").collect(Collectors.joining());
      return new Answer("https://recorded", (rows.isEmpty() ? "" : header + rows).getBytes(StandardCharsets.UTF_8));
    }

    List<String> taken() {
      List<String> all = List.copyOf(asked);
      asked.clear();
      return all;
    }

    void corrects(String day, String from, String to) {
      String line = content.lines().filter(l -> l.contains(day + "," + from + ",")).findFirst().orElseThrow();
      content = content.replace(line, line.replace("," + from + ",", "," + to + ","));
    }

    void withholds(String day) {
      content = content.lines().filter(l -> !l.contains(day)).map(l -> l + "\n").collect(Collectors.joining());
    }
  }

  @Override
  int start(Map<String, String> settings) {
    server = Server.start(settings, bank); // Its clock is the real one, so it asks for other days than these tests.
    return server.port();
  }

  @BeforeEach
  void load() throws Exception {
    try (InputStream in = getClass().getResourceAsStream("/ecb/2024-12-20-to-2025-01-07.csv")) {
      recorded = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    bank.content = recorded;
  }

  private RateService at(Instant now) {
    return new RateService(Database.from(environment), bank, Clock.fixed(now, ZoneOffset.UTC));
  }

  private List<Processed> work(Instant now) {
    return at(now).work("test", () -> false);
  }

  /** The server has its own clock and would also work on what is planned. */
  private void collectAlone(String firstDay) {
    server.close();
    at(MONDAY).collect(ORGANISATION, LocalDate.parse(firstDay));
  }

  private List<String> rows(String query) throws SQLException {
    try (Connection c = asOwner(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(query)) {
      List<String> rows = new ArrayList<>();
      while (r.next()) {
        rows.add(r.getString(1));
      }
      return rows;
    }
  }

  private List<String> versions(String day) throws SQLException {
    return rows("select quote_ccy || ' ' || rate || ' ' || version from fx_observation where session = '" + day
        + "' order by quote_ccy, version");
  }

  private String job() throws SQLException {
    return rows("select state || ' ' || attempts || ' ' || coalesce(last_error, '') from job where kind = 'RATES' "
        + "order by queue_position desc").getFirst();
  }

  // --- Downloading ---

  @Test
  void nothingIsAskedUntilSomebodyTurnsItOnAndNothingAfterItIsOff() throws Exception {
    server.close();
    work(MONDAY);
    assertEquals(List.of(), bank.taken());
    collectAlone("2025-01-02");
    atlas("stop-rates", ORGANISATION);
    work(MONDAY);
    assertEquals(List.of(), bank.taken());
  }

  @Test
  void theFirstDownloadHasEveryRateOfTheAnswerAndItsOrigin() throws Exception {
    collectAlone("2024-12-20");
    assertNull(work(Instant.parse("2025-01-07T15:20:00Z")).getFirst().error());
    assertEquals(List.of("2024-12-20 2025-01-07"), bank.taken());
    List<String> expected = recorded.lines().skip(1).map(l -> l.split(","))
        .map(f -> f[6] + " " + f[2] + " " + f[7]).sorted().toList();
    assertEquals(20, expected.size(), "ten days, two currencies");
    assertEquals(expected, rows("select session || ' ' || quote_ccy || ' ' || rate from fx_observation order by 1"));
    assertEquals(List.of("20"), rows("""
        select count(*) from fx_observation o join fx_download d on d.id = o.download_id
        join source_file f on f.organisation_id = d.organisation_id and f.sha256 = d.sha256
        where split_part(convert_from(f.content, 'UTF8'), E'\\n', o.row_number + 1)
          like '%,' || o.quote_ccy || ',EUR,%' || o.session || ',' || o.rate || ',%'"""));
    assertEquals(List.of("2025-01-03 13:15:00+00"), rows("select (observed_at at time zone 'UTC') || '+00' "
        + "from fx_observation where session = '2025-01-03' and quote_ccy = 'USD'"));
  }

  @Test
  void eachDayIsAskedForOnceAndLooksBack() throws Exception {
    collectAlone("2025-01-02");
    work(FRIDAY);
    assertEquals(List.of("2025-01-02 2025-01-03"), bank.taken());
    work(FRIDAY.plus(Duration.ofHours(5)));
    work(Instant.parse("2025-01-05T20:00:00Z")); // Sunday.
    work(MONDAY.minus(Duration.ofMinutes(10)));
    assertEquals(List.of(), bank.taken());
    work(MONDAY);
    assertEquals(List.of("2025-01-02 2025-01-06"), bank.taken(), "no further back than the first day");
    assertEquals(6, count("fx_observation"));
  }

  @Test
  void afterALongPauseNothingIsLeftOut() throws Exception {
    collectAlone("2024-12-20");
    work(Instant.parse("2024-12-23T15:20:00Z"));
    bank.taken();
    bank.down = "off";
    work(Instant.parse("2025-03-03T15:20:00Z"));
    assertEquals("2024-12-23 2025-03-03", bank.taken().getFirst());
    sql("update job set state = 'FAILED' where state = 'QUEUED'");
    bank.down = null;
    bank.content = recorded + recorded.lines().filter(l -> l.contains("2025-01-07"))
        .map(l -> l.replace("2025-01-07", "2025-03-03") + "\n").collect(Collectors.joining());
    work(Instant.parse("2025-03-03T16:20:00Z"));
    assertEquals("2024-12-23 2025-03-03", bank.taken().getFirst());
    work(Instant.parse("2025-03-04T15:20:00Z"));
    assertEquals("2025-02-02 2025-03-04", bank.taken().getFirst(), "a month, once it has caught up");
  }

  @Test
  void aLateRateIsAskedForEveryHalfHourAndNeverFilledIn() throws Exception {
    collectAlone("2025-01-02");
    bank.withholds("2025-01-03");
    work(FRIDAY);
    assertEquals(List.of(), versions("2025-01-03"));
    assertEquals(2, count("fx_observation"), "those of the day before are not carried over");
    bank.taken();
    work(FRIDAY.plus(Duration.ofMinutes(29)));
    assertEquals(List.of(), bank.taken());
    bank.content = recorded;
    work(FRIDAY.plus(Duration.ofMinutes(30)));
    assertEquals(List.of("GBP 0.82993 1", "USD 1.0299 1"), versions("2025-01-03"));
    work(FRIDAY.plus(Duration.ofMinutes(90)));
    assertEquals(1, bank.taken().size(), "and then no more");
  }

  @Test
  void oneCurrencyAloneIsNotEnough() throws Exception {
    collectAlone("2025-01-03");
    bank.content = recorded.lines().filter(l -> !l.startsWith("EXR.D.GBP.EUR.SP00.A,D,GBP,EUR,SP00,A,2025-01-03"))
        .map(l -> l + "\n").collect(Collectors.joining());
    work(FRIDAY);
    bank.taken();
    work(FRIDAY.plus(Duration.ofMinutes(30)));
    assertEquals(1, bank.taken().size());
  }

  @Test
  void aProviderThatIsDownIsAskedThreeTimesAndThenAgainLater() throws Exception {
    collectAlone("2025-01-03");
    bank.down = "Answered with status 503";
    assertEquals("Answered with status 503", work(FRIDAY).getFirst().error());
    assertEquals("QUEUED 1 Answered with status 503", job());
    work(FRIDAY);
    assertEquals(1, bank.taken().size(), "not at once");
    for (int attempt = 2; attempt <= 3; attempt++) {
      sql("update job set available_at = now()"); // Stands in for waiting.
      work(FRIDAY);
    }
    assertEquals("FAILED 3 Answered with status 503", job());
    assertEquals(0, count("fx_observation") + count("fx_download"));
    JsonNode status = atlas("status").json();
    assertEquals("NEEDS_ATTENTION", status.get("status").asText());
    assertEquals(1, status.get("failed_jobs").asInt());
    bank.down = null;
    work(FRIDAY.plus(Duration.ofMinutes(30)));
    assertEquals(2, versions("2025-01-03").size());
    assertEquals(0, atlas("status").json().get("failed_jobs").asInt());
  }

  @Test
  void anAnswerNobodyUnderstandsIsKeptAndNothingIsTakenFromIt() throws Exception {
    collectAlone("2025-01-02");
    bank.content = recorded.replace("2025-01-03,1.0299,A", "2025-01-03,1.0299,E");
    assertTrue(work(FRIDAY).getFirst().error().contains("OBS_STATUS"));
    assertTrue(job().startsWith("FAILED 1 "), job());
    assertEquals(0, count("fx_observation"));
    assertEquals(1, count("fx_download"));
    assertEquals(List.of("t"), rows("select convert_from(content, 'UTF8') like '%1.0299,E%' from source_file "
        + "where sha256 = (select sha256 from fx_download)"));
  }

  @Test
  void aRateThatDisappearsRefusesTheAnswer() throws Exception {
    collectAlone("2025-01-02");
    work(FRIDAY);
    bank.withholds("2025-01-02");
    bank.corrects("2025-01-03", "1.0299", "1.0300");
    assertTrue(work(MONDAY).getFirst().error().contains("2025-01-02"));
    assertEquals(List.of("GBP 0.83118 1", "USD 1.0321 1"), versions("2025-01-02"));
    assertEquals(List.of("GBP 0.82993 1", "USD 1.0299 1"), versions("2025-01-03"), "nothing of it is taken");
  }

  @Test
  void aChangedRateIsOneMoreVersionAndTheSameRateWrittenDifferentlyIsNot() throws Exception {
    collectAlone("2025-01-02");
    work(FRIDAY);
    bank.corrects("2025-01-03", "1.0299", "1.02990");
    bank.corrects("2025-01-03", "0.82993", "0.82994");
    work(MONDAY);
    assertEquals(List.of("GBP 0.82993 1", "GBP 0.82994 2", "USD 1.0299 1"), versions("2025-01-03"));
    bank.corrects("2025-01-03", "0.82994", "0.82993");
    work(Instant.parse("2025-01-07T15:20:00Z"));
    assertEquals("GBP 0.82993 3", versions("2025-01-03").get(2), "also back to what it was");
  }

  @Test
  void turningItOnAgainComparesEverythingAgain() throws Exception {
    collectAlone("2025-01-02");
    work(FRIDAY);
    bank.taken();
    at(FRIDAY).collect(ORGANISATION, LocalDate.parse("2024-12-20"));
    work(FRIDAY.plusSeconds(60));
    assertEquals(List.of("2024-12-20 2025-01-03"), bank.taken());
    assertEquals(List.of("GBP 0.82965 1", "USD 1.039 1"), versions("2024-12-20"));
  }

  @Test
  void severalServersDownloadOnce() throws Exception {
    collectAlone("2025-01-02");
    try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
      List<Callable<List<Processed>>> servers = Stream.generate(() -> (Callable<List<Processed>>) () -> work(FRIDAY))
          .limit(8).toList();
      for (Future<List<Processed>> f : pool.invokeAll(servers)) {
        f.get();
      }
    }
    assertEquals(1, bank.taken().size());
    assertEquals(4, count("fx_observation"));
  }

  @Test
  void aWorkerThatLostItsClaimStoresNoRate() throws Exception {
    collectAlone("2025-01-02");
    RateSource slow = (currencies, from, to) -> {
      try {
        sql("update job set lease_until = now() - interval '1 second'"); // It took longer than its lease.
      } catch (SQLException e) {
        throw new IllegalStateException(e);
      }
      assertNull(work(FRIDAY).getFirst().error());
      return bank.fetch(currencies, from, to);
    };
    List<Processed> late = new RateService(Database.from(environment), slow, Clock.fixed(FRIDAY, ZoneOffset.UTC))
        .work("slow", () -> false);
    assertEquals("Lease lost, result discarded", late.getFirst().error());
    assertEquals(4, count("fx_observation"));
  }

  @Test
  void calculationsAndDownloadsDoNotTakeEachOthersJobs() throws Exception {
    collectAlone("2025-01-02");
    String run = submit(EXAMPLES.resolve("batches"));
    work(FRIDAY);
    assertEquals("QUEUED", rows("select state from job where run_id = '" + run + "'").getFirst());
    sql("insert into job (organisation_id, kind, rate_collection_id, from_day, to_day, planned_at) "
        + "select organisation_id, 'RATES', id, '2025-01-02', '2025-01-03', now() from rate_collection");
    assertEquals(1, atlas("work").json().get("completed").size());
    assertEquals("QUEUED 0 ", job());
  }

  @Test
  void whatIsStoredCannotBeChangedAndTheServerMayNot() throws Exception {
    collectAlone("2025-01-02");
    work(FRIDAY);
    for (String table : List.of("rate_collection", "fx_download", "fx_observation")) {
      assertThrows(SQLException.class, () -> sql("delete from " + table));
      assertThrows(SQLException.class, () -> sql("update " + table + " set organisation_id = organisation_id"));
      assertThrows(SQLException.class, () -> sql("truncate " + table + " cascade"));
    }
    try (Connection c = Database.from(environment).open(); Statement s = c.createStatement()) {
      assertThrows(SQLException.class, () -> s.execute("update fx_observation set rate = 1"));
    }
    assertThrows(SQLException.class, () -> sql("insert into job (organisation_id, kind) select organisation_id, "
        + "'RATES' from rate_collection"), "a download needs its days");
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
  }

  @Test
  void theCommandChecksItsArguments() throws Exception {
    server.close();
    assertEquals(0, atlas("collect-rates", ORGANISATION, "2025-01-02").exit());
    for (String day : List.of("2001-12-31", "2999-01-01", "yesterday")) {
      assertEquals(2, atlas("collect-rates", ORGANISATION, day).exit(), day);
    }
    assertEquals(2, atlas("collect-rates", "Nobody", "2025-01-02").exit());
  }

  // --- Incidents ---

  private ScheduleService schedule(Instant now) {
    return new ScheduleService(Database.from(environment), Clock.fixed(now, ZoneOffset.UTC));
  }

  private List<String> open() throws SQLException {
    return rows("select kind || ' ' || session from incident where resolved_at is null and kind like 'RATE%' "
        + "order by session");
  }

  /** The files of a session are due six hours after the close at 21:00 UTC, so its rates are needed at 1:00. */
  private void schedule() throws Exception {
    collectAlone("2025-01-02");
    schedule(FRIDAY).set(ORGANISATION, BOOK, SourceFile.read(EXAMPLES.resolve("batches/calendar.json")),
        LocalDate.parse("2025-01-02"), Duration.ofHours(6), inbox);
  }

  @Test
  void aMissingRateIsAnIncidentTwoHoursBeforeTheFilesAreDue() throws Exception {
    schedule();
    bank.withholds("2025-01-03");
    work(FRIDAY);
    schedule(Instant.parse("2025-01-04T00:59:59Z")).check();
    assertEquals(List.of(), open());
    schedule(Instant.parse("2025-01-04T01:00:00Z")).check();
    assertEquals(List.of("RATE_MISSING 2025-01-03"), open());
    bank.content = recorded;
    work(Instant.parse("2025-01-04T01:10:00Z"));
    schedule(Instant.parse("2025-01-04T01:11:00Z")).check();
    assertEquals(List.of(), open());
  }

  @Test
  void noRateIsMissedBeforeItIsPublishedOrWithoutACollection() throws Exception {
    collectAlone("2025-01-02");
    schedule(FRIDAY).set(ORGANISATION, BOOK, SourceFile.read(EXAMPLES.resolve("batches/calendar.json")),
        LocalDate.parse("2025-01-02"), Duration.ofMinutes(1), inbox);
    work(Instant.parse("2025-01-02T15:20:00Z"));
    // One minute after the close less two hours is 19:01 UTC.
    schedule(Instant.parse("2025-01-03T19:00:59Z")).check();
    assertEquals(List.of(), open());
    schedule(Instant.parse("2025-01-03T19:01:00Z")).check();
    assertEquals(List.of("RATE_MISSING 2025-01-03"), open());
    at(FRIDAY).stop(ORGANISATION);
    schedule(Instant.parse("2025-01-03T19:02:00Z")).check();
    assertEquals(List.of(), open());
  }

  /** New York trades on 26 December, when TARGET is closed. */
  @Test
  void aSessionOnAClosingDayMissesNoRate() throws Exception {
    Path calendar = made.resolve("with-december.json");
    Files.writeString(calendar, Files.readString(EXAMPLES.resolve("batches/calendar.json")).replaceAll("\\s", "")
        .replace("example-1", "example-2").replace("\"sessions\":[", "\"sessions\":["
            + Stream.of("2024-12-26", "2024-12-27", "2024-12-30")
                .map(d -> "{\"date\":\"" + d + "\",\"close\":\"16:00\"},").collect(Collectors.joining())));
    server.close();
    at(MONDAY).collect(ORGANISATION, LocalDate.parse("2024-12-20"));
    Instant now = Instant.parse("2024-12-30T12:00:00Z");
    schedule(now).set(ORGANISATION, BOOK, SourceFile.read(calendar), LocalDate.parse("2024-12-26"),
        Duration.ofHours(6), inbox);
    schedule(now).check();
    assertEquals(List.of("RATE_MISSING 2024-12-27"), open());
  }

  // --- Runs that used a rate that was changed ---

  @Test
  void aChangedRateMarksTheRunsThatUsedItUntilTheyAreReplaced() throws Exception {
    String run = calculated(EXAMPLES.resolve("batches"));
    calculated(nextDay);
    String path = "/v1/books/" + bookId + "/runs";
    String report = new String(analyst.get(path + "/" + run + "/report").body(), StandardCharsets.UTF_8);
    at(MONDAY).collect(ORGANISATION, LocalDate.parse("2025-01-02"));
    workAlone(FRIDAY);
    assertEquals(List.of(false, false), marked(path));
    bank.corrects("2025-01-03", "1.0299", "1.0300");
    workAlone(MONDAY);

    assertEquals(List.of(true, true), marked(path), "one closes with it and the other opens with it");
    JsonNode used = analyst.get(path + "/" + run).json().get("replacedRates");
    assertEquals(1, used.size());
    assertEquals("2025-01-03 USD 1.0299 1.0300", used.get(0).get("day").asText() + " "
        + used.get(0).get("currency").asText() + " " + used.get(0).get("used").asText() + " "
        + used.get(0).get("now").asText());
    assertEquals(report, new String(analyst.get(path + "/" + run + "/report").body(), StandardCharsets.UTF_8),
        "its figures stay as they were");

    schedule(MONDAY).set(ORGANISATION, BOOK, SourceFile.read(EXAMPLES.resolve("batches/calendar.json")),
        LocalDate.parse("2025-01-07"), Duration.ofHours(6), inbox);
    schedule(MONDAY).check();
    assertEquals(List.of("RATE_REPLACED 2025-01-03", "RATE_REPLACED 2025-01-06"), open());
    calculated(changed(EXAMPLES.resolve("batches"), "with-the-new-rate", "1.0299", "1.0300"));
    schedule(MONDAY).check();
    assertEquals(List.of("RATE_REPLACED 2025-01-06"), open());
    assertFalse(marked(path + "?current=true").getLast(), "the new revision uses the new rate");
    assertEquals(3, analyst.get(path).json().get("items").size());
    at(MONDAY).stop(ORGANISATION);
    schedule(MONDAY).check();
    assertEquals(List.of(), open(), "nothing is open that the release before would not know");
    assertTrue(marked(path).contains(true), "the runs stay marked");
  }

  @Test
  void aRateThatIsChangedBackMarksNothing() throws Exception {
    calculated(EXAMPLES.resolve("batches"));
    at(MONDAY).collect(ORGANISATION, LocalDate.parse("2025-01-02"));
    workAlone(FRIDAY);
    bank.corrects("2025-01-03", "1.0299", "1.0300");
    workAlone(MONDAY);
    assertEquals(List.of(true), marked("/v1/books/" + bookId + "/runs"));
    bank.corrects("2025-01-03", "1.0300", "1.0299");
    workAlone(MONDAY);
    assertEquals(List.of(false), marked("/v1/books/" + bookId + "/runs"));
  }

  @Test
  void anotherRateThanTheProvidersIsNotMarked() throws Exception {
    calculated(changed(EXAMPLES.resolve("batches"), "own-rate", "1.0299", "1.0298"));
    at(MONDAY).collect(ORGANISATION, LocalDate.parse("2025-01-02"));
    workAlone(FRIDAY);
    bank.corrects("2025-01-03", "1.0299", "1.0300");
    workAlone(MONDAY);
    assertEquals(List.of(false), marked("/v1/books/" + bookId + "/runs"));
  }

  /** The server plans with the real date, whose rates the recorded answer does not have. Its jobs are put aside. */
  private void workAlone(Instant now) throws Exception {
    for (int i = 0; i < 50; i++) {
      sql("update job set state = 'FAILED', lease_until = null where kind = 'RATES' and state <> 'SUCCEEDED'");
      sql("update job set planned_at = '2000-01-01' where kind = 'RATES'");
      List<Processed> done = work(now);
      if (done.size() == 1 && done.getFirst().error() == null) {
        return;
      }
    }
    throw new AssertionError("The server was always first");
  }

  private List<Boolean> marked(String path) throws Exception {
    List<Boolean> marks = new ArrayList<>();
    analyst.get(path).json().get("items").forEach(r -> marks.add(r.get("rateReplaced").asBoolean()));
    return marks;
  }

  // --- The page ---

  @Test
  void everyDayHasItsRatesOrTheReasonForNone() throws Exception {
    at(MONDAY).collect(ORGANISATION, LocalDate.parse("2024-12-31"));
    bank.withholds("2025-01-02");
    workAlone(FRIDAY);
    bank.corrects("2025-01-03", "1.0299", "1.0300");
    workAlone(MONDAY);
    JsonNode page = analyst.get("/v1/books/" + bookId + "/rates?from=2024-12-30&to=2025-01-06").json();
    List<String> days = new ArrayList<>();
    page.get("days").forEach(d -> days.add(d.get("day").asText().substring(5) + " " + d.get("state").asText()));
    assertEquals(List.of("01-06 PUBLISHED", "01-05 CLOSED", "01-04 CLOSED", "01-03 PUBLISHED", "01-02 MISSING",
        "01-01 CLOSED", "12-31 PUBLISHED", "12-30 NOT_COLLECTED"), days);
    JsonNode dollar = page.get("days").get(3).get("rates").get(1);
    assertEquals("USD", dollar.get("currency").asText());
    assertEquals("1.0300", dollar.get("current").get("rate").asText());
    assertEquals(2, dollar.get("current").get("version").asInt());
    assertEquals("1.0299", dollar.get("replaced").get(0).get("rate").asText());
    assertEquals("2024-12-31", page.get("firstDay").asText());
    assertEquals(0, page.get("days").get(4).get("rates").size());

    assertEquals(31, analyst.get("/v1/books/" + bookId + "/rates").json().get("days").size());
    assertEquals(400, analyst.get("/v1/books/" + bookId + "/rates?from=2025-01-02&to=2025-01-01").status());
    assertEquals(400, analyst.get("/v1/books/" + bookId + "/rates?from=2024-01-01&to=2024-12-31").status());
    grant("mo", "PORTFOLIO_MANAGER");
    assertEquals(403, new Session("mo").get("/v1/books/" + bookId + "/rates").status());
    assertEquals(404, new Session("eve").get("/v1/books/" + bookId + "/rates").status());
  }

  @Test
  void ratesBelongToOneOrganisation() throws Exception {
    collectAlone("2025-01-02");
    work(FRIDAY);
    atlas("register", "Other organisation", "Other book");
    try (Connection c = asOwner(); Statement s = c.createStatement();
        ResultSet r = s.executeQuery("select organisation_id from book where name = 'Other book'")) {
      r.next();
      assertEquals(List.of(), RateStore.observations(c, r.getObject(1, java.util.UUID.class),
          LocalDate.parse("2025-01-01"), LocalDate.parse("2025-01-31")));
    }
  }
}
