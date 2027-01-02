package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import atlas.adapters.ReviewStore.ReviewEvent;
import atlas.adapters.RunStore;
import atlas.application.Method;
import atlas.application.MethodSwitch;
import atlas.application.Methods;
import atlas.application.RefusedException;
import atlas.application.RunService;
import atlas.domain.InvalidInputException;
import atlas.domain.Shocks;
import atlas.ingestion.InputFiles;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.PublishedReport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Runs of the draft of method 3 that went through the database. */
class StoredMethodThreeIT extends ApiTestBase {
  private static final String DRAFT_ONLY = "No calculation method of this version of Atlas uses an FX policy";

  @Test
  void theReleasedVersionTakesNoFxPolicy() throws Exception {
    Outcome refused = atlas("register-fx-policy", ORGANISATION, BOOK, EXAMPLES.resolve("fx-policy.json").toString());
    assertEquals(2, refused.exit());
    assertEquals(DRAFT_ONLY, refused.json().get("reason").asText());
    assertEquals(0, count("book_reference where kind = 'FX_POLICY'"));
  }

  @Test
  void aRunKeepsCashRatesAndUnroundedFiguresByCurrency() throws Exception {
    UUID run = friday();
    assertTrue(draft().recheck(run).matches());
    assertEquals(List.of("USD 8579.00"), texts("select currency || ' ' || amount from cash_result"));
    assertEquals(List.of("GBP EUR 0.82993", "USD EUR 1.0299"),
        texts("select currency || ' ' || quote_base || ' ' || rate from fx_result order by currency"));
    assertEquals(1, count("run_result where base_currency = 'GBP' and closing_cash_usd is null "
        + "and closing_usd_per_eur is null and closing_gbp_per_eur is null"));
    // Method 2 gives the same, to the last digit.
    assertEquals(List.of("27691.2356", "28485.1574", "805.8355", "-11.9138"), texts("select round(amount, 4)::text from "
        + "run_measure where measure in ('OPENING', 'CLOSING', 'NET_FLOW', 'PNL') order by array_position("
        + "array['OPENING', 'CLOSING', 'NET_FLOW', 'PNL'], measure)"));
    assertEquals(0, count("(select sum(case when measure = 'PNL' then -amount else amount end) as gap from run_measure "
        + "where measure not in ('OPENING', 'CLOSING', 'NET_FLOW')) x where gap <> 0"));
    for (String table : List.of("run_measure", "cash_result", "fx_result")) {
      assertThrows(SQLException.class, () -> sql("delete from " + table), table);
    }
  }

  /** The columns with dollars and pounds in their names stay for methods 1 and 2, which also keep unrounded figures. */
  @Test
  void anOlderMethodWritesWhatItAlwaysWroteAndTheMeasures() throws Exception {
    calculated(dir);
    assertEquals(1, count("run_result where base_currency is null and closing_cash_usd = 8579 and closing_usd_per_eur = 1.0299"));
    assertEquals(0, count("cash_result"));
    assertEquals(0, count("fx_result"));
    assertEquals(11, count("run_measure where currency = 'GBP'"));
    sql("alter table run_result disable trigger all");
    for (String wrong : List.of("closing_cash_usd = null", "base_currency = 'GBP'", "data_state = 'INVALID', risk_state = 'UNAVAILABLE'")) {
      assertThrows(SQLException.class, () -> sql("update run_result set " + wrong), wrong);
    }
  }

  @Test
  void theNextSessionOpensFromTheTablesByCurrency() throws Exception {
    friday();
    pinned(nextDay, "one.json", "one.json");
    UUID monday = calculated(draft(), nextDay);
    JsonNode report = JSON.readTree(draft().result(monday).report());
    assertEquals("VERIFIED", report.get("inputs").get("opening_book").asText());
    assertEquals("READY_FOR_REVIEW", report.get("status").asText());
  }

  /**
   * 200 London shares are quoted at 260 pence on Friday and at 2.60 pounds when Monday opens. That is no difference. The
   * same number in pence would be one.
   */
  @Test
  void aPriceInPenceIsKeptAsMoneyForTheNextSession() throws Exception {
    share(dir, "2025-01-02", "GBX,250", "2025-01-03", "GBX,260");
    share(nextDay, "2025-01-03", "GBP,2.60", "2025-01-06", "GBP,2.70");
    UUID friday = friday();
    assertEquals(List.of("GB-SHARE GBP 2.60", "US0378331005 USD 243.36"), texts("select instrument_id || ' ' || currency "
        + "|| ' ' || closing_price from holding_result where closing_price_usd is null order by 1"));
    sql("alter table holding_result disable trigger all");
    for (String wrong : List.of("currency = null", "closing_price = null", "closing_price_usd = 1", "currency = 'GBp'")) {
      assertThrows(SQLException.class, () -> sql("update holding_result set " + wrong), wrong);
    }
    pinned(nextDay, "one.json", "one.json");
    JsonNode report = JSON.readTree(draft().result(calculated(draft(), nextDay)).report());
    assertEquals(List.of("VERIFIED", "READY_FOR_REVIEW"),
        List.of(report.get("inputs").get("opening_book").asText(), report.get("status").asText()), report.toString());
    JsonNode stored = JSON.readTree(draft().result(friday).report());
    assertEquals("29005.16", stored.get("closing_gbp").asText());
    // The same shock as in the policy, calculated from the stored holdings and not from the files.
    JsonNode shocks = stored.get("shocks");
    Shocks same = new Shocks(new BigDecimal(shocks.get("equity").asText()), new BigDecimal(shocks.get("usd").asText()));
    String stressed = Database.from(environment).inTransaction(c ->
        RunStore.closingBook(c, friday).orElseThrow().stress(same).stressedGbp().setScale(2, RoundingMode.HALF_EVEN).toPlainString());
    assertEquals(stored.get("stressed_gbp").asText(), stressed);
  }

  /**
   * 900 pounds at the opening. 800 of them become 1,000 dollars for a fee of one pound, and the dollars are paid out. The
   * next session opens with both balances, and a difference in pounds stops it although the dollars agree.
   */
  @Test
  void everyBalanceIsStoredAndOpensTheNextSession() throws Exception {
    pounds(dir, "2025-01-02", "900.00", "2025-01-03", "99.00");
    append(dir, "ACTIVITY", "2025-01-03", "event_id=fx-1,occurred_at=2025-01-03T11:00:00-05:00,sequence=8,type=CONVERSION,"
        + "amount=-800,fee=1,currency=GBP,other_currency=USD,other_amount=1000");
    append(dir, "ACTIVITY", "2025-01-03", "event_id=out-1,occurred_at=2025-01-03T12:00:00-05:00,sequence=9,type=FLOW,"
        + "amount=-1000,currency=USD");
    pounds(nextDay, "2025-01-03", "99.00", "2025-01-06", "99.00");
    UUID friday = friday();
    JsonNode stored = JSON.readTree(draft().result(friday).report());
    assertEquals("READY_FOR_REVIEW", stored.get("status").asText(), stored.toString());
    assertTrue(draft().recheck(friday).matches());
    assertEquals(List.of("GBP 99.00", "USD 8579.00"), texts("select currency || ' ' || amount from cash_result order by 1"));
    // 1000 dollars are worth 805.8355 pounds at the closing rates, and 800 were given for them.
    assertEquals(List.of("5.8355"), texts("select round(amount, 4)::text from run_measure where measure = 'CONVERSION'"));
    assertEquals(0, count("(select sum(case when measure = 'PNL' then -amount else amount end) as gap from run_measure "
        + "where measure not in ('OPENING', 'CLOSING', 'NET_FLOW')) x where gap <> 0"));
    JsonNode shocks = stored.get("shocks");
    Shocks same = new Shocks(new BigDecimal(shocks.get("equity").asText()), new BigDecimal(shocks.get("usd").asText()));
    assertEquals(stored.get("stressed_gbp").asText(), Database.from(environment).inTransaction(c -> RunStore.closingBook(c, friday)
        .orElseThrow().stress(same).stressedGbp().setScale(2, RoundingMode.HALF_EVEN).toPlainString()));
    JsonNode cash = analyst.get(runPath(friday.toString())).json().get("currencies").get("cash");
    assertEquals("[{\"currency\":\"USD\",\"opening\":\"10000.00\",\"expected\":\"8579.00\"},"
        + "{\"currency\":\"GBP\",\"opening\":\"900.00\",\"expected\":\"99.00\"}]", cash.toString());

    pinned(nextDay, "one.json", "one.json");
    JsonNode monday = JSON.readTree(draft().result(calculated(draft(), nextDay)).report());
    assertEquals(List.of("VERIFIED", "READY_FOR_REVIEW"),
        List.of(monday.get("inputs").get("opening_book").asText(), monday.get("status").asText()), monday.toString());
  }

  @Test
  void aBreakInPoundsIsNotHiddenByDollarsThatAgree() throws Exception {
    pounds(dir, "2025-01-02", "99.00", "2025-01-03", "99.00");
    pounds(nextDay, "2025-01-03", "98.00", "2025-01-06", "97.00");
    friday();
    pinned(nextDay, "one.json", "one.json");
    UUID run = calculated(draft(), nextDay);
    JsonNode shown = analyst.get(runPath(run.toString())).json();
    assertEquals("BLOCKED", shown.get("data").asText());
    List<String> found = new ArrayList<>();
    shown.get("exceptions").forEach(e -> found.add(e.get("kind").asText() + " " + e.path("currency").asText() + " "
        + e.path("expected").asText(e.path("previousClose").asText()) + " " + e.path("reported").asText(e.path("opening").asText())));
    assertEquals(List.of("CASH GBP 98.00 97.00", "OPENING GBP 99.00 98.00"), found.stream().sorted().toList());
  }

  /** Adds a balance in pounds to both cash files. Every event so far is in dollars and says so. */
  private static void pounds(Path set, String opening, String before, String closing, String now) throws IOException {
    append(set, "OPENING_CASH", opening, "as_of=" + opening + ",currency=GBP,amount=" + before + ",basis=TRADE_DATE");
    append(set, "CONTROL_CASH", closing, "as_of=" + closing + ",currency=GBP,amount=" + now + ",basis=TRADE_DATE");
    ObjectNode manifest = (ObjectNode) JSON.readTree(set.resolve("manifest.json").toFile());
    for (JsonNode batch : manifest.get("batches")) {
      if (batch.get("role").asText().equals("ACTIVITY")) {
        Path file = set.resolve(batch.get("file").asText());
        String wide = Files.readString(file).lines().map(l -> l + (l.startsWith("event_id") ? ",currency,other_currency,other_amount" : ",USD,,"))
            .collect(Collectors.joining("\n", "", "\n"));
        Files.writeString(file, wide);
        ((ObjectNode) batch).put("sha256", sha256(wide.getBytes(StandardCharsets.UTF_8)));
      }
    }
    JSON.writeValue(set.resolve("manifest.json").toFile(), manifest);
  }

  private static void share(Path set, String opening, String before, String closing, String now) throws IOException {
    append(set, "INSTRUMENTS", closing, "instrument_id=GB-SHARE,symbol=UKS,venue=XLON,currency=GBP,price_unit=GBX,valid_from=2020-01-01");
    append(set, "OPENING_POSITIONS", opening, "as_of=" + opening + ",instrument_id=GB-SHARE,units=200");
    append(set, "CONTROL_POSITIONS", closing, "as_of=" + closing + ",instrument_id=GB-SHARE,units=200");
    for (String[] price : List.of(new String[] {opening, before}, new String[] {closing, now})) {
      String[] quote = price[1].split(",");
      append(set, "PRICES", price[0], "instrument_id=GB-SHARE,session_date=" + price[0] + ",observed_at=" + price[0]
          + "T16:00:00-05:00,available_at=" + price[0] + "T18:00:00-05:00,currency=" + quote[0] + ",raw_close=" + quote[1]
          + ",source_id=px");
    }
  }

  /** Adds one row to the file of a role and session, whatever the order of its columns. */
  private static void append(Path set, String role, String session, String cells) throws IOException {
    ObjectNode manifest = (ObjectNode) JSON.readTree(set.resolve("manifest.json").toFile());
    Map<String, String> row = Arrays.stream(cells.split(",")).map(c -> c.split("=", 2))
        .collect(Collectors.toMap(c -> c[0], c -> c[1]));
    for (JsonNode batch : manifest.get("batches")) {
      if (batch.get("role").asText().equals(role) && batch.get("session").asText().equals(session)) {
        Path file = set.resolve(batch.get("file").asText());
        String text = Files.readString(file);
        String more = text + Arrays.stream(text.lines().findFirst().orElseThrow().split(",")).map(c -> row.getOrDefault(c, ""))
            .collect(Collectors.joining(",")) + "\n";
        Files.writeString(file, more);
        ((ObjectNode) batch).put("sha256", sha256(more.getBytes(StandardCharsets.UTF_8)))
            .put("row_count", batch.get("row_count").asInt() + 1);
        JSON.writeValue(set.resolve("manifest.json").toFile(), manifest);
        return;
      }
    }
    throw new AssertionError(role + " " + session);
  }

  /** The first session of method 3 opens from a run that has no FX policy. */
  @Test
  void theFirstSessionOpensFromARunOfMethodTwo() throws Exception {
    useMethodTwo("2025-01-03");
    submit(dir);
    atlas("work");
    register(policy(p -> { }));
    use("2025-01-06");
    pinned(nextDay, "one.json", "one.json");
    JsonNode report = JSON.readTree(draft().result(calculated(draft(), nextDay)).report());
    assertEquals("VERIFIED", report.get("inputs").get("opening_book").asText());
  }

  @Test
  void aBookNeedsAPolicyFromTheOpeningOn() throws Exception {
    String reason = assertThrows(InvalidInputException.class, () -> use("2025-01-03")).getMessage();
    assertEquals("Method 3 needs an FX policy that applied on 2025-01-02, when its first session opens", reason);
    register(policy(p -> p.put("effective_from", "2025-01-03")));
    assertThrows(InvalidInputException.class, () -> use("2025-01-03"));
    use("2025-01-06");
  }

  @Test
  void onlyTheRegisteredPolicyInForceIsTaken() throws Exception {
    register(policy(p -> { }));
    use("2025-01-03");
    Files.writeString(dir.resolve("one.json"), policy(p -> p.put("window_minutes", 60)));
    pinned(dir, "one.json", "one.json");
    assertEquals("FX_POLICY_NOT_REGISTERED", refused(dir));
    // A later version applies from Friday on, so the old one may open the session and not close it.
    String later = policy(p -> p.put("version", "2").put("effective_from", "2025-01-03").put("recorded_at", "2025-01-02T12:00:00Z"));
    register(later);
    Files.writeString(dir.resolve("one.json"), policy(p -> { }));
    Files.writeString(dir.resolve("two.json"), later);
    pinned(dir, "one.json", "one.json");
    assertEquals("FX_POLICY_NOT_CURRENT", refused(dir));
    pinned(dir, "one.json", "two.json");
    UUID run = calculated(draft(), dir);
    assertEquals("2", JSON.readTree(draft().result(run).report()).get("inputs").get("fx_policy").get("closing").get("version").asText());
  }

  /** Monday opens with the rates of Friday, so a policy that was made later and dates back does not touch its opening. */
  @Test
  void theOpeningKeepsThePolicyOfThePreviousClose() throws Exception {
    UUID friday = friday();
    String late = policy(p -> p.put("version", "2").put("effective_from", "2025-01-03").put("recorded_at", "2025-01-05T12:00:00Z"));
    register(late);
    Files.writeString(nextDay.resolve("two.json"), late);
    pinned(nextDay, "two.json", "two.json");
    assertEquals("FX_POLICY_NOT_CURRENT", refused(nextDay));
    pinned(nextDay, "one.json", "two.json");
    calculated(draft(), nextDay);
    // A reviewer of Friday sees that its cutoff leaves this version out.
    assertTrue(analyst.get(runPath(friday.toString()) + "/reviews").json().path("laterPolicy").asText()
        .startsWith("training-fx version 2, recorded 2025-01-05"));
  }

  @Test
  void aRunWhosePolicyWasReplacedIsMarked() throws Exception {
    UUID run = friday();
    assertFalse(analyst.get(runPath(run.toString())).json().get("rulesReplaced").asBoolean());
    register(policy(p -> p.put("version", "2").put("recorded_at", "2025-01-01T12:00:00Z")));
    assertTrue(analyst.get(runPath(run.toString())).json().get("rulesReplaced").asBoolean());
  }

  /** A policy written today judges the files of last week, which could not know it. */
  @Test
  void theTrialPutsThePoliciesInAndStoresNothing() throws Exception {
    useMethodTwo("2025-01-03");
    submit(dir);
    submit(nextDay);
    atlas("work");
    MethodSwitch trial = new MethodSwitch(Database.from(environment), draft());
    assertEquals(List.of("No registered FX policy applied on 2025-01-02", "No registered FX policy applied on 2025-01-03"),
        trial.check(ORGANISATION, BOOK, 3).sessions().stream().map(MethodSwitch.Session::reason).sorted().toList());
    register(policy(p -> p.put("recorded_at", "2026-06-01T00:00:00Z")));
    MethodSwitch.Check check = trial.check(ORGANISATION, BOOK, 3);
    assertEquals(2, check.sessions().size());
    assertTrue(check.same(), check.toString());
    register(policy(p -> p.put("version", "2").put("recorded_at", "2026-06-02T00:00:00Z").put("fixing_time", "16:00")));
    assertTrue(trial.check(ORGANISATION, BOOK, 3).sessions().stream().allMatch(s -> s.problems().size() == 2), "both closes");
    assertEquals(2, count("run"));
  }

  /**
   * The exchange trades on Friday 3 January and, in this policy, nobody fixes a rate. The reviewer sees that in the
   * browser and on the published page.
   */
  @Test
  void aReviewerSeesThatARateWasCarried() throws Exception {
    Consumer<ObjectNode> closed = p -> ((ArrayNode) p.get("fixing_calendar").get("closures")).add("2025-01-03");
    register(policy(closed));
    use("2025-01-03");
    Files.writeString(dir.resolve("one.json"), policy(closed));
    replace("fx-closing.csv", "2025-01-03T", "2025-01-02T");
    pinned(dir, "one.json", "one.json");
    UUID run = calculated(draft(), dir);
    JsonNode shown = analyst.get(runPath(run.toString())).json();
    assertEquals("READY_FOR_REVIEW", shown.get("data").asText());
    JsonNode currencies = shown.get("currencies");
    assertEquals("{\"session\":\"2025-01-03\",\"currency\":\"USD\",\"fixedOn\":\"2025-01-02\",\"ageDays\":1}",
        currencies.get("carriedRates").get(0).toString());
    assertEquals(List.of(2, 0, 0), List.of(currencies.get("carriedRates").size(), currencies.get("lateRates").size(),
        currencies.get("policyChanges").size()));
    assertEquals("{\"amount\":\"34385.00\",\"currency\":\"USD\"}", currencies.get("effects").get(0).get("opening").toString());
    assertEquals("GBP", currencies.get("effects").get(0).get("effect").get("currency").asText());

    Method three = Methods.DRAFT.choose(3);
    ValidationResult set = three.validate(SourceFile.read(dir.resolve("manifest.json")), InputFiles.in(dir), false);
    String page = Database.from(environment).inTransaction(c -> new String(PublishedReport.write(set,
        three.calculate(set), RunStore.run(c, UUID.fromString(bookId), run).orElseThrow(), List.of(
            new ReviewEvent(UUID.randomUUID(), "APPROVE", "rita", "Seen", List.of(), OffsetDateTime.now())),
        RunStore.result(c, run).orElseThrow().report(), List.of()).html().content(), StandardCharsets.UTF_8));
    assertTrue(page.contains("<strong>Older exchange rate.</strong> The session of 2025-01-03 uses the USD rate of "
        + "2025-01-02, 1 day old, because nothing was fixed on 2025-01-03."), page);
    assertTrue(page.contains("Effect of each currency"), page);
  }

  @Test
  void anOlderMethodSaysNothingAboutCurrencies() throws Exception {
    assertFalse(analyst.get(runPath(calculated(dir))).json().has("currencies"));
  }

  private UUID friday() throws Exception {
    register(policy(p -> { }));
    use("2025-01-03");
    pinned(dir, "one.json", "one.json");
    return calculated(draft(), dir);
  }

  private RunService draft() {
    return new RunService(Database.from(environment), Methods.DRAFT);
  }

  private void use(String firstSession) {
    new MethodSwitch(Database.from(environment), draft()).use(ORGANISATION, BOOK, 3, LocalDate.parse(firstSession));
  }

  private static UUID calculated(RunService service, Path set) {
    RunService.Submission sent = service.submit(set.resolve("manifest.json"), d -> { });
    assertTrue(sent.run() != null, () -> sent.refused().problems().toString());
    service.work("test");
    return sent.run().runId();
  }

  private String refused(Path set) {
    return assertThrows(RefusedException.class, () -> draft().submit(set.resolve("manifest.json"), d -> { })).code();
  }

  private void register(String policy) throws IOException {
    Path file = made.resolve("fx-" + UUID.randomUUID() + ".json");
    Files.writeString(file, policy);
    draft().registerFxPolicy(ORGANISATION, BOOK, file);
  }

  /** The names are of files in the folder of the set. */
  private static void pinned(Path set, String opening, String closing) throws IOException {
    if (!Files.exists(set.resolve("one.json"))) {
      Files.writeString(set.resolve("one.json"), policy(p -> { }));
    }
    ObjectNode manifest = (ObjectNode) JSON.readTree(set.resolve("manifest.json").toFile());
    ObjectNode both = manifest.putObject("fx_policy");
    both.putObject("opening").put("file", opening).put("sha256", sha256(Files.readAllBytes(set.resolve(opening))));
    both.putObject("closing").put("file", closing).put("sha256", sha256(Files.readAllBytes(set.resolve(closing))));
    JSON.writeValue(set.resolve("manifest.json").toFile(), manifest);
  }

  private static String policy(Consumer<ObjectNode> change) throws IOException {
    ObjectNode policy = (ObjectNode) JSON.readTree(EXAMPLES.resolve("fx-policy.json").toFile());
    change.accept(policy);
    return new String(JSON.writeValueAsBytes(policy), StandardCharsets.UTF_8);
  }
}
