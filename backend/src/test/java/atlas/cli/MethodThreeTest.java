package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.application.BatchSession;
import atlas.application.Method;
import atlas.application.Methods;
import atlas.domain.CloseResult;
import atlas.domain.InvalidInputException;
import atlas.ingestion.FxPolicy;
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
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The FX policy and the currencies of method 3, which only tests can reach until it is released. */
class MethodThreeTest extends BatchSetTestBase {
  private static final Method TWO = Methods.DRAFT.choose(2);
  private static final Method THREE = Methods.DRAFT.choose(3);
  private static final LocalDate FRIDAY = LocalDate.parse("2025-01-03");

  @BeforeEach
  void pin() throws IOException {
    pinFxPolicy();
  }

  @Test
  void aDraftIsNotReleased() throws IOException {
    assertEquals(Set.of(1, 2), Methods.RELEASED.numbers());
    Outcome refused = run("close", "--method", "3", dir.resolve("manifest.json").toString());
    assertEquals(2, refused.exit());
    assertTrue(refused.text().contains("does not have"), refused.text());
  }

  /** The worked close, to the penny and beyond. */
  @Test
  void dollarsGiveTheFiguresOfMethodTwo() throws IOException {
    CloseResult three = THREE.calculate(accepted(THREE));
    JsonNode report = report(THREE);
    ObjectNode held = (ObjectNode) report.get("holdings").get(AAPL);
    assertEquals(List.of("USD", "243.36", "243.36", "USD"), Stream.of("currency", "closing_price", "quoted_price",
        "price_unit").map(added -> held.remove(added).asText()).toList());
    assertEquals("0.00", ((ObjectNode) report.get("drivers_gbp")).remove("conversion").asText());
    editManifest(m -> m.remove("fx_policy"));
    CloseResult two = TWO.calculate(accepted(TWO));
    assertEquals(List.of("-11.91", "28485.16"), List.of(report.get("pnl_gbp").asText(), report.get("closing_gbp").asText()));
    assertEquals(0, two.figures().closing().compareTo(three.figures().closing()));
    assertEquals(0, two.figures().attribution().currency().compareTo(three.figures().attribution().currency()));
    for (Map.Entry<String, JsonNode> field : report(TWO).properties()) {
      if (!Set.of("input_sha256", "inputs").contains(field.getKey())) {
        assertEquals(field.getValue(), report.get(field.getKey()), field.getKey());
      }
    }
  }

  @Test
  void theReportNamesThePoliciesAndTheEffectOfEachCurrency() throws IOException {
    JsonNode report = report(THREE);
    assertEquals("{\"currency\":\"USD\",\"opening\":\"34385.00\",\"effect\":\"17.42\",\"base_currency\":\"GBP\"}",
        report.get("currency_effects").get(0).toString());
    assertEquals(1, report.get("currency_effects").size());
    for (String close : List.of("opening", "closing")) {
      JsonNode policy = report.get("inputs").get("fx_policy").get(close);
      assertEquals(List.of("training-fx", "1", "ECB_REFERENCE", "REFERENCE"), List.of(policy.get("id").asText(),
          policy.get("version").asText(), policy.get("fixing").asText(), policy.get("rate_type").asText()));
    }
    for (String empty : List.of("carried_rates", "late_rates", "fx_policy_changes")) {
      assertEquals("[]", report.get(empty).toString());
    }
  }

  /** The answers were worked out by model-validation/fx_policy.py, which shares no code with Atlas. */
  @ParameterizedTest
  @CsvFileSource(resources = "/fx-policy.csv", numLinesToSkip = 1)
  void agreesWithTheSecondImplementation(LocalDate opening, LocalDate closing, String noFixing, Integer maxDays,
      String openingUsd, String openingGbp, String closingUsd, String closingGbp, String expected) throws IOException {
    moveTo(opening, closing);
    String policy = policy(p -> {
      p.put("no_fixing", noFixing).remove("max_carry_days");
      if (maxDays != null) {
        p.put("max_carry_days", maxDays);
      }
    });
    pinFxPolicies(policy, policy);
    rates("fx-opening.csv", opening, openingUsd, openingGbp);
    rates("fx-closing.csv", closing, closingUsd, closingGbp);
    assertEquals(expected == null ? "" : expected, problems().stream()
        .map(p -> p.file() + ":" + (p.row() == null ? "" : p.row()) + ":" + (p.column() == null ? "" : p.column()) + ":"
            + p.code()).sorted().collect(Collectors.joining(";")));
  }

  /** New York trades on Easter Monday and nothing is fixed in Frankfurt. */
  @Test
  void aCarriedRateIsNamedWithItsAgeAndChangesNoStatus() throws IOException {
    moveTo(LocalDate.parse("2025-04-17"), LocalDate.parse("2025-04-21"));
    pinFxPolicy();
    String thursday = "fx|2025-04-17T14:15:00+02:00|2025-04-17T16:00:00+02:00";
    rates("fx-opening.csv", LocalDate.parse("2025-04-17"), thursday, thursday);
    rates("fx-closing.csv", LocalDate.parse("2025-04-21"), thursday, thursday);
    JsonNode report = report(THREE);
    assertEquals("[{\"session\":\"2025-04-21\",\"currency\":\"USD\",\"fixed_on\":\"2025-04-17\",\"age_days\":4},"
        + "{\"session\":\"2025-04-21\",\"currency\":\"GBP\",\"fixed_on\":\"2025-04-17\",\"age_days\":4}]",
        report.get("carried_rates").toString());
    assertEquals("READY_FOR_REVIEW", report.get("status").asText());
    assertEquals("0.00", report.get("drivers_gbp").get("currency").asText());
    assertEquals("PT103H45M", report.get("fx_fixing_to_close").get("closing").asText());
  }

  @Test
  void aRateThatWasPublishedLateIsShown() throws IOException {
    replace("fx-closing.csv", "2025-01-03T16:00:00+01:00,EUR", "2025-01-04T14:15:00+01:00,EUR");
    editBatch("fx-closing.csv", b -> b.put("exported_at", "2025-01-04T14:00:00Z").put("received_at", "2025-01-04T14:00:00Z"));
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T15:00:00Z"));
    assertEquals("[]", report(THREE).get("late_rates").toString(), "24 hours are not more than 24 hours");
    replace("fx-closing.csv", "2025-01-04T14:15:00+01:00,EUR,USD", "2025-01-04T14:15:01+01:00,EUR,USD");
    replace("fx-closing.csv", "2025-01-04T14:15:00+01:00,EUR,GBP", "2025-01-04T14:15:01+01:00,EUR,GBP");
    assertEquals("{\"session\":\"2025-01-03\",\"currency\":\"USD\",\"published_after\":\"PT24H1S\"}",
        report(THREE).get("late_rates").get(0).toString());
  }

  @Test
  void aChangedSourceIsNamedAndAProlongedCalendarIsNot() throws IOException {
    String before = policy(p -> { });
    pinFxPolicies(before, policy(p -> p.put("version", "2").put("effective_from", "2025-01-03")
        .put("fixing", "WMR_1600").put("rate_type", "MID")));
    assertEquals("[{\"setting\":\"fixing\",\"before\":\"ECB_REFERENCE\",\"after\":\"WMR_1600\"},"
        + "{\"setting\":\"rate_type\",\"before\":\"REFERENCE\",\"after\":\"MID\"}]",
        report(THREE).get("fx_policy_changes").toString());
    pinFxPolicies(before, policy(p -> {
      p.put("version", "2").put("effective_from", "2025-01-03");
      ((ObjectNode) p.get("fixing_calendar")).put("to", "2026-12-31");
    }));
    JsonNode report = report(THREE);
    assertEquals("[]", report.get("fx_policy_changes").toString());
    assertEquals("2", report.get("inputs").get("fx_policy").get("closing").get("version").asText());
  }

  /** Each close is judged by its own policy. */
  @Test
  void ratesMustComeFromTheSystemInThePolicyOfTheirClose() throws IOException {
    String other = policy(p -> p.put("version", "2").put("producing_system", "Another system"));
    pinFxPolicies(policy(p -> { }), other);
    assertEquals(List.of("fx-closing.csv"), files(Code.POLICY_MISMATCH));
    pinFxPolicies(other, policy(p -> { }));
    assertEquals(List.of("fx-opening.csv"), files(Code.POLICY_MISMATCH));
    pinFxPolicies(policy(p -> p.put("fixing_time", "16:00")), policy(p -> { }));
    assertEquals(List.of("fx-opening.csv"), files(Code.FX_FIXING_MISMATCH));
  }

  @Test
  void theMessagesSayWhatToDo() throws IOException {
    replace("fx-closing.csv", "T14:15", "T08:00");
    assertEquals(List.of("Fixed at 08:00 in Europe/Berlin. The FX policy takes the rates of 14:15, give or take 5 minutes"),
        messages());
    copyAgain();
    String closed = policy(p -> ((com.fasterxml.jackson.databind.node.ArrayNode) p.get("fixing_calendar").get("closures"))
        .add("2025-01-03"));
    pinFxPolicies(closed, closed);
    assertEquals(List.of("Nothing was fixed on that day. The session uses the rates of 2025-01-02"),
        messages().stream().distinct().toList());
    String refuses = closed.replace("\"CARRY_PREVIOUS\",\"max_carry_days\":4", "\"REFUSE\"");
    pinFxPolicies(refuses, refuses);
    assertEquals(List.of("Nothing is fixed on 2025-01-03, and the FX policy carries no rate"), messages());
    String tooShort = policy(p -> ((ObjectNode) p.get("fixing_calendar")).put("to", "2025-01-02").putArray("closures"));
    pinFxPolicies(tooShort, tooShort);
    assertEquals(List.of("The fixing calendar of this FX policy, 2024-12-31 to 2025-01-02, does not say which rates "
        + "count on 2025-01-03"), messages());
  }

  @Test
  void aCurrencyWithoutARateIsNamed() throws IOException {
    String text = Files.readString(dir.resolve("fx-closing.csv"));
    supply("fx-closing.csv", text.lines().filter(l -> !l.contains("USD")).collect(Collectors.joining("\n", "", "\n")), 1);
    assertEquals(List.of("No EUR/USD rate for 2025-01-03"), messages());
  }

  // --- The manifest ---

  @Test
  void bothPoliciesMustBeThereFitAndBeKnown() throws IOException {
    refused("applies from 2025-01-03 and not yet on 2025-01-02", p -> p.put("effective_from", "2025-01-03"), p -> { });
    refused("applies from 2025-01-04 and not yet on 2025-01-03", p -> { }, p -> p.put("effective_from", "2025-01-04"));
    refused("recorded after the knowledge cutoff", p -> { }, p -> p.put("recorded_at", "2025-02-01T00:00:00Z"));
    refused("another organisation or book", p -> p.put("book", "Other"), p -> { });
    refused("another organisation or book", p -> { }, p -> p.put("organisation", "Other"));
    refused("Only a book in GBP", p -> { }, p -> p.put("base_currency", "EUR"));
    refused("Only a book in GBP", p -> p.put("quote_base", "USD"), p -> { });
    pinFxPolicy();
    Files.writeString(dir.resolve("fx-policy-closing.json"), policy(p -> p.put("window_minutes", 6)));
    assertTrue(refusal(THREE).contains("FX policy does not match its checksum"));
    editManifest(m -> m.remove("fx_policy"));
    assertTrue(refusal(THREE).contains("manifest.fx_policy is missing"));
  }

  /** An older method must not accept a policy that it would then ignore. */
  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void anOlderMethodKnowsNoFxPolicy(int method) {
    assertEquals("manifest has unexpected field fx_policy", refusal(Methods.DRAFT.choose(method)));
  }

  // --- The policy file ---

  @Test
  void nothingHasADefault() throws IOException {
    FxPolicy.read(policy(p -> { }).getBytes(StandardCharsets.UTF_8));
    JSON.readTree(policy(p -> { })).fieldNames().forEachRemaining(field ->
        assertThrows(InvalidInputException.class, () -> read(p -> p.remove(field)), field));
    for (String field : List.of("from", "to", "closures")) {
      assertThrows(InvalidInputException.class, () -> read(p -> ((ObjectNode) p.get("fixing_calendar")).remove(field)), field);
    }
    assertThrows(InvalidInputException.class, () -> read(p -> p.put("extra", "1")));
  }

  @ParameterizedTest
  @CsvSource({"no_fixing, LATEST", "no_fixing, REFUSE", "rate_type, CLOSE", "base_currency, GBX", "quote_base, eur",
      "fixing_time, 2:15 pm", "fixing_time, 25:00", "fixing_zone, +01:00", "fixing_zone, Europe/Atlantis",
      "producing_system, ' '", "effective_from, 1 January", "recorded_at, 2024-12-31"})
  void anUnclearPolicyIsRefused(String field, String value) {
    assertThrows(InvalidInputException.class, () -> read(p -> p.put(field, value)));
  }

  @ParameterizedTest
  @CsvSource({"window_minutes, -1, 0, 60, 61", "late_after_hours, 0, 1, 999, 1000", "max_carry_days, 0, 1, 31, 32"})
  void numbersHaveLimits(String field, int below, int lowest, int highest, int above) throws IOException {
    read(p -> p.put(field, lowest));
    read(p -> p.put(field, highest));
    for (int wrong : List.of(below, above)) {
      assertThrows(InvalidInputException.class, () -> read(p -> p.put(field, wrong)));
    }
    assertThrows(InvalidInputException.class, () -> read(p -> p.put(field, "5")));
    assertThrows(InvalidInputException.class, () -> read(p -> p.put(field, 5.5)));
  }

  @Test
  void closuresAreDifferentDaysWithinTheCalendar() {
    for (List<String> wrong : List.of(List.of("2025-04-18", "2025-04-18"), List.of("2026-01-01"), List.of("2024-12-30"))) {
      assertThrows(InvalidInputException.class, () -> read(p -> {
        var closures = ((ObjectNode) p.get("fixing_calendar")).putArray("closures");
        wrong.forEach(closures::add);
      }), wrong.toString());
    }
    assertThrows(InvalidInputException.class,
        () -> read(p -> ((ObjectNode) p.get("fixing_calendar")).put("to", "2024-12-30").putArray("closures")));
  }

  @Test
  void aCarriedRateIsAgedInCalendarDays() throws IOException {
    FxPolicy policy = read(p -> { });
    assertEquals(FRIDAY, policy.fixingDay(FRIDAY));
    assertEquals(LocalDate.parse("2025-04-17"), policy.fixingDay(LocalDate.parse("2025-04-21")));
    assertThrows(InvalidInputException.class,
        () -> read(p -> p.put("max_carry_days", 3)).fixingDay(LocalDate.parse("2025-04-21")));
    assertThrows(InvalidInputException.class, () -> policy.fixingDay(LocalDate.parse("2024-12-30")));
    // The days before the calendar are unknown, so nobody can say that one of them was the last with a fixing.
    FxPolicy late = read(p -> ((ObjectNode) p.get("fixing_calendar")).put("from", "2025-04-18").putArray("closures")
        .add("2025-04-18").add("2025-04-21"));
    assertThrows(InvalidInputException.class, () -> late.fixingDay(LocalDate.parse("2025-04-21")));
  }

  private static FxPolicy read(Consumer<ObjectNode> change) {
    try {
      return FxPolicy.read(policy(change).getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }

  private static String policy(Consumer<ObjectNode> change) throws IOException {
    ObjectNode policy = (ObjectNode) JSON.readTree(EXAMPLES.resolve("fx-policy.json").toFile());
    change.accept(policy);
    return policy.toString();
  }

  private void refused(String reason, Consumer<ObjectNode> opening, Consumer<ObjectNode> closing) throws IOException {
    pinFxPolicies(policy(opening), policy(closing));
    String found = refusal(THREE);
    assertTrue(found.contains(reason), found);
  }

  private String refusal(Method method) {
    return assertThrows(InvalidInputException.class, () -> validate(method)).getMessage();
  }

  private List<Problem> problems() {
    return validate(THREE).problems();
  }

  private List<String> messages() {
    return problems().stream().map(Problem::message).toList();
  }

  private List<String> files(Code code) {
    List<Problem> found = problems();
    assertTrue(found.stream().allMatch(p -> p.code() == code), found.toString());
    assertFalse(found.isEmpty());
    return found.stream().map(Problem::file).toList();
  }

  private ValidationResult validate(Method method) {
    return method.validate(SourceFile.read(dir.resolve("manifest.json")), InputFiles.in(dir), true);
  }

  private ValidationResult accepted(Method method) {
    ValidationResult set = validate(method);
    assertEquals(List.of(), set.problems());
    return set;
  }

  private JsonNode report(Method method) {
    ValidationResult set = accepted(method);
    return new BatchSession(method, SourceFile.read(dir.resolve("manifest.json")), set, method.calculate(set), null).report();
  }
}
