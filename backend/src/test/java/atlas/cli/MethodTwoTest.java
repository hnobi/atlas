package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.application.BatchSession;
import atlas.application.Method;
import atlas.application.Methods;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Problem;
import atlas.ingestion.Problem.Code;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** F2, F3 and F7. Rules of method 2, which only tests can reach until it is released. */
class MethodTwoTest extends BatchSetTestBase {
  private static final Method TWO = Methods.RELEASED.choose(2);

  @Test
  void aDraftIsNotReleased() {
    assertEquals(Set.of(1, 2), Methods.RELEASED.numbers());
    assertEquals(2, TWO.number());
  }

  /** The answers were worked out by model-validation/export_times.py, which shares no code with Atlas. */
  @ParameterizedTest
  @CsvFileSource(resources = "/export-times.csv", numLinesToSkip = 1)
  void agreesWithTheSecondImplementation(String file, String close, String exportedAt, int errors) throws IOException {
    closeAt(close);
    editBatch(file, b -> b.put("exported_at", exportedAt));
    List<Problem> found = early(TWO);
    assertEquals(errors, found.size(), found.toString());
    assertTrue(found.stream().allMatch(p -> p.file().equals(file)), found.toString());
    assertEquals(List.of(), early(Methods.RELEASED.choose(1)), "method 1 never had this rule");
  }

  @Test
  void theMessageNamesBothTimes() throws IOException {
    editBatch("control-cash.csv", b -> b.put("exported_at", "2025-01-03T15:30:00-05:00"));
    assertEquals(List.of(new Problem(Code.EXPORTED_TOO_EARLY, "control-cash.csv", null, null, null,
        "Exported at 2025-01-03T20:30:00Z, before the session of 2025-01-03 closed at 2025-01-03T21:00:00Z. "
            + "Export it again after the close")), problems(TWO));
    copyAgain();
    editBatch("prices-closing.csv", b -> b.put("exported_at", "2025-01-03T19:00:00Z"));
    assertEquals(List.of(new Problem(Code.EXPORTED_TOO_EARLY, "prices-closing.csv", 1, 2, "available_at",
        "Available at 2025-01-03T23:00:00Z, after the file was exported at 2025-01-03T19:00:00Z")), problems(TWO));
  }

  @Test
  void everyFileThatIsTooEarlyIsListed() throws IOException {
    for (String file : List.of("control-positions.csv", "control-cash.csv", "actions.csv", "fx-closing.csv")) {
      editBatch(file, b -> b.put("exported_at", "2025-01-03T12:00:00Z"));
    }
    assertEquals(Set.of("control-positions.csv", "control-cash.csv", "actions.csv", "fx-closing.csv"),
        early(TWO).stream().map(Problem::file).collect(Collectors.toSet()));
  }

  @Test
  void anExternalValuationIsAStatementToo() throws IOException {
    supplyValuation("2025-01-03,28485.16,805.84,-11.91,p1,ext");
    assertEquals(List.of(), problems(TWO));
    editBatch("valuation.csv", b -> b.put("exported_at", "2025-01-03T20:59:59Z"));
    assertEquals(List.of("valuation.csv"), early(TWO).stream().map(Problem::file).toList());
  }

  /** A date the calendar does not have is reported as such and must not stop the other checks. */
  @Test
  void aSessionThatDoesNotExistHasNoClose() throws IOException {
    editBatch("control-cash.csv", b -> b.put("session", "2025-01-05"));
    assertEquals(List.of(), early(TWO));
    assertTrue(problems(TWO).stream().anyMatch(p -> p.code() == Code.WRONG_SESSION));
  }

  // --- Both rates from one fixing ---

  /** The answers were worked out by model-validation/fx_fixing.py, which shares no code with Atlas. */
  @ParameterizedTest
  @CsvFileSource(resources = "/fx-fixing.csv", numLinesToSkip = 1)
  void ratesComeFromOneFixing(LocalDate opening, LocalDate closing, String openingUsd, String openingGbp,
      String closingUsd, String closingGbp, String expected) throws IOException {
    moveTo(opening, closing);
    rates("fx-opening.csv", opening, openingUsd, openingGbp);
    rates("fx-closing.csv", closing, closingUsd, closingGbp);
    assertEquals(List.of(), problems(Methods.RELEASED.choose(1)), "method 1 never had this rule");
    List<Problem> found = problems(TWO);
    assertTrue(found.stream().allMatch(p -> p.code() == Code.FX_FIXING_MISMATCH), found.toString());
    assertEquals(expected == null ? "" : expected, found.stream()
        .map(p -> p.file() + ":" + p.row() + ":" + p.column()).collect(Collectors.joining(";")));
  }

  @Test
  void theMessageNamesBothRowsOrBothTimes() throws IOException {
    replace("fx-closing.csv", "2025-01-03T14:15:00+01:00,2025-01-03T16:00:00+01:00,EUR,GBP,0.82993,fx-2",
        "2025-01-03T14:16:00+01:00,2025-01-03T16:00:00+01:00,EUR,GBP,0.82993,private-name");
    assertEquals(List.of("Row 1 and row 2 differ in source_id, observed_at. "
        + "Both rates of a session must come from one fixing"), problems(TWO).stream().map(Problem::message).toList());
    copyAgain();
    replace("fx-closing.csv", "T14:15", "T08:00");
    assertEquals(List.of("Fixed at 08:00 in Europe/Berlin, but the opening rates at 14:15. "
        + "Both sessions must use the same fixing time"), problems(TWO).stream().map(Problem::message).toList());
  }

  /**
   * Worked by hand. Berlin fixes at 14:15 and New York closes at 16:00. That is 13:15 and 21:00 UTC in January. Europe
   * changes its clocks on 30 March 2025 and New York on 9 March, so the gap is an hour shorter in the weeks between.
   */
  @ParameterizedTest
  @CsvSource({"2025-01-02, 2025-01-03, PT7H45M, PT7H45M", "2025-03-28, 2025-03-31, PT6H45M, PT7H45M",
      "2025-03-07, 2025-03-10, PT7H45M, PT6H45M", "2025-10-24, 2025-10-27, PT7H45M, PT6H45M"})
  void theReportSaysHowLongBeforeTheCloseTheRatesWereFixed(LocalDate opening, LocalDate closing, String first,
      String second) throws IOException {
    moveTo(opening, closing);
    JsonNode gap = report(TWO).get("fx_fixing_to_close");
    assertEquals(List.of(first, second), List.of(gap.get("opening").asText(), gap.get("closing").asText()));
  }

  @Test
  void anEarlyCloseCanComeBeforeTheRates() throws IOException {
    closeAt("08:00"); // 13:00 UTC, a quarter of an hour before the fixing.
    supply("activity.csv", Files.readString(dir.resolve("activity.csv")).replace("T09:00", "T06:00").replace("T10:15", "T07:15"), 2);
    assertEquals("PT-15M", report(TWO).get("fx_fixing_to_close").get("closing").asText());
  }

  /** The residual can only find a mistake in the program, so it must not read like a check of the data. */
  @Test
  void theArithmeticCheckIsNoEvidence() throws IOException {
    JsonNode two = report(TWO);
    assertEquals("0.00", two.get("arithmetic_check_gbp").asText());
    assertFalse(two.has("residual_gbp"));
    assertEquals(Set.of("units", "cash", "external_valuation"), Set.copyOf(names(two.get("evidence"))));
    JsonNode one = report(Methods.RELEASED.choose(1));
    assertEquals("0.00", one.get("residual_gbp").asText());
    assertFalse(one.has("arithmetic_check_gbp") || one.has("fx_fixing_to_close"));
  }

  private static List<String> names(JsonNode node) {
    List<String> names = new ArrayList<>();
    node.fieldNames().forEachRemaining(names::add);
    return names;
  }

  private JsonNode report(Method method) {
    SourceFile manifest = SourceFile.read(dir.resolve("manifest.json"));
    ValidationResult set = method.validate(manifest, InputFiles.in(dir), true);
    assertEquals(List.of(), set.problems());
    return new BatchSession(method, manifest, set, method.calculate(set), null).report();
  }

  /** A mistake that already has a message does not get a second one. */
  @Test
  void aRateThatIsWrongForAnotherReasonIsNotCompared() throws IOException {
    for (String[] change : new String[][] {{"2025-01-03T14:15:00+01:00,2025-01-03T16:00:00+01:00,EUR,GBP",
        "2025-01-02T14:15:00+01:00,2025-01-03T16:00:00+01:00,EUR,GBP", "STALE_OBSERVATION"},
        {"EUR,GBP,0.82993,fx-2", "EUR,GBP,0.82993,", "INVALID_VALUE"}}) {
      replace("fx-closing.csv", change[0], change[1]);
      assertEquals(List.of(change[2]), problems(TWO).stream().map(p -> p.code().name()).toList());
      copyAgain();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"batches", "batches-cash-break", "batches-next-day", "batches-valuation-break",
      "batches-rejected"})
  void theExamplesGetTheSameAnswerFromBothMethods(String example) {
    Function<Method, List<Problem>> judged = m -> problems(m, EXAMPLES.resolve(example));
    assertEquals(judged.apply(Methods.RELEASED.choose(1)), judged.apply(TWO));
  }

  private void rates(String file, LocalDate session, String usd, String gbp) throws IOException {
    StringBuilder text = new StringBuilder("session_date,source_id,observed_at,available_at,base_ccy,quote_ccy,rate\n");
    text.append(session).append(',').append(usd.replace('|', ',')).append(",EUR,USD,1.03\n");
    text.append(session).append(',').append(gbp.replace('|', ',')).append(",EUR,GBP,0.83\n");
    supply(file, text.toString(), 2);
  }

  /** Moves the whole set to other sessions. Local times stay, so offsets follow the clocks of each place. */
  private void moveTo(LocalDate opening, LocalDate closing) throws IOException {
    Map<String, LocalDate> days = Map.of(
        "2025-01-02", opening, "2025-01-03", closing, "2025-01-04", closing.plusDays(1));
    String calendar = "{\"calendar_id\":\"XNYS\",\"version\":\"moved\",\"source\":\"test\",\"zone\":\"America/New_York\","
        + "\"fx_fixing_zone\":\"Europe/Berlin\",\"sessions\":[{\"date\":\"" + opening + "\",\"close\":\"16:00\"},"
        + "{\"date\":\"" + closing + "\",\"close\":\"16:00\"}],\"closures\":[]}";
    Files.writeString(dir.resolve("calendar.json"), calendar);
    Path manifest = dir.resolve("manifest.json");
    Files.writeString(manifest, move(Files.readString(manifest), days));
    editManifest(m -> ((ObjectNode) m.get("calendar")).put("sha256", sha256(calendar.getBytes(StandardCharsets.UTF_8))));
    try (Stream<Path> files = Files.list(dir)) {
      for (Path f : files.filter(f -> f.toString().endsWith(".csv")).toList()) {
        String text = move(Files.readString(f), days);
        supply(f.getFileName().toString(), text, (int) text.lines().count() - 1);
      }
    }
  }

  private static String move(String text, Map<String, LocalDate> days) {
    String moved = Pattern.compile("(2025-01-0[234])(T[0-9:]{8})([+-]0[15]:00)").matcher(text).replaceAll(m -> {
      ZoneId zone = ZoneId.of(m.group(3).startsWith("-") ? "America/New_York" : "Europe/Berlin");
      return days.get(m.group(1)).atTime(LocalTime.parse(m.group(2).substring(1))).atZone(zone)
          .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    });
    return Pattern.compile("2025-01-0[234]").matcher(moved).replaceAll(m -> days.get(m.group()).toString());
  }

  private List<Problem> problems(Method method) {
    return problems(method, dir);
  }

  private static List<Problem> problems(Method method, Path set) {
    return method.validate(SourceFile.read(set.resolve("manifest.json")), InputFiles.in(set), true).problems();
  }

  private List<Problem> early(Method method) {
    return problems(method).stream().filter(p -> p.code() == Code.EXPORTED_TOO_EARLY).toList();
  }

  /** Both sessions close at this hour, New York time. */
  private void closeAt(String hour) throws IOException {
    Path calendar = dir.resolve("calendar.json");
    String text = Files.readString(calendar).replace("16:00", hour);
    Files.writeString(calendar, text);
    editManifest(m -> ((ObjectNode) m.get("calendar"))
        .put("sha256", sha256(text.getBytes(StandardCharsets.UTF_8))));
  }
}
