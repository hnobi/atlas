package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import atlas.application.BatchSession;
import atlas.application.Method;
import atlas.application.Methods;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Problem;
import atlas.ingestion.Problem.Code;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** F6. What each check rests on. Method 2 never calls evidence independent that only says so itself. */
class EvidenceTest extends BatchSetTestBase {
  private static final Method ONE = Methods.RELEASED.choose(1);
  private static final Method TWO = Methods.RELEASED.choose(2);
  private static final String AGREES = "2025-01-03,28485.16,805.84,-11.91,p1,ext";
  private static final String DIFFERS = "2025-01-03,28480.16,805.84,-16.91,p1,ext";

  // --- The level of each check ---

  @Test
  void aDifferentNameIsADeclarationAndNoMore() throws IOException {
    assertEvidence("DECLARED", "DECLARED", "MISSING", "UNVERIFIED");
    // Case 6 of the assessment. Atlas cannot know that this is the same system.
    editBatch("control-cash.csv", b -> b.put("producing_system", "Fabricated order system 2"));
    assertEvidence("DECLARED", "DECLARED", "MISSING", "UNVERIFIED");
    supplyValuation(AGREES);
    assertEvidence("DECLARED", "DECLARED", "DECLARED", "VERIFIED");
  }

  /** Case 7 of the assessment, for each file that a valuation could share. */
  @ParameterizedTest
  @CsvSource({"prices-opening.csv, Fabricated price file", "prices-closing.csv, FABRICATED PRICE FILE",
      "fx-opening.csv, Fabricated FX file", "fx-closing.csv, fabricated fx FILE"})
  void aValuationFromTheSourceOfPricesOrRatesVerifiesNothing(String market, String system) throws IOException {
    supplyValuation(AGREES);
    for (String f : List.of("prices-opening.csv", "prices-closing.csv", "fx-opening.csv", "fx-closing.csv")) {
      editBatch(f, b -> b.put("producing_system", "Somebody else"));
    }
    editBatch("valuation.csv", b -> b.put("producing_system", "Valuer"));
    assertEvidence("DECLARED", "DECLARED", "DECLARED", "VERIFIED");
    editBatch(market, b -> b.put("producing_system", system));
    editBatch("valuation.csv", b -> b.put("producing_system", system.toLowerCase()));
    assertEvidence("DECLARED", "DECLARED", "SHARED_SOURCE", "UNVERIFIED");
    assertEquals("VERIFIED", report(ONE).get("external_valuation").asText(), "method 1 is not touched");
    assertFalse(report(ONE).has("evidence"));
  }

  /** Sharing a source weakens an agreement. It never excuses a difference. */
  @Test
  void aDifferenceStillBlocks() throws IOException {
    supplyValuation(DIFFERS);
    editBatch("valuation.csv", b -> b.put("producing_system", "Fabricated price file"));
    JsonNode r = assertEvidence("DECLARED", "DECLARED", "SHARED_SOURCE", "BREAK");
    assertEquals("BLOCKED", r.get("status").asText());
  }

  /** Units and cash are judged on their own: the custodian may also use the shared prices. */
  @Test
  void theOtherFilesDoNotShareItsLevel() throws IOException {
    supplyValuation(AGREES);
    for (String f : List.of("control-positions.csv", "control-cash.csv", "valuation.csv")) {
      editBatch(f, b -> b.put("producing_system", "Fabricated price file"));
    }
    assertEvidence("DECLARED", "DECLARED", "SHARED_SOURCE", "UNVERIFIED");
  }

  @Test
  void theFiguresDoNotDependOnTheEvidence() throws IOException {
    supplyValuation(AGREES);
    JsonNode declared = report(TWO);
    editBatch("valuation.csv", b -> b.put("producing_system", "Fabricated price file"));
    JsonNode shared = report(TWO);
    for (String same : List.of("status", "risk_status", "pnl_gbp", "closing_gbp", "drivers_gbp", "exceptions")) {
      assertEquals(declared.get(same), shared.get(same), same);
    }
  }

  // --- The same records on both sides ---

  @Test
  void aLedgerFileIsNoControlOfItself() throws IOException {
    twoHoldings();
    supply("control-positions.csv", Files.readString(dir.resolve("opening-positions.csv")), 2);
    assertCopy("control-positions.csv", "opening-positions.csv");
    copyAgain();
    supply("control-cash.csv", Files.readString(dir.resolve("opening-cash.csv")), 1);
    assertCopy("control-cash.csv", "opening-cash.csv");
  }

  @Test
  void neitherOrderNorColumnsNorQuotesHideACopy() throws IOException {
    twoHoldings();
    supply("control-positions.csv",
        "units,instrument_id,as_of\r\n\"7\",ZERO,2025-01-02\r\n100," + AAPL + ",\"2025-01-02\"\r\n", 2);
    assertCopy("control-positions.csv", "opening-positions.csv");
  }

  @Test
  void oneOtherRowMakesItAnotherRecord() throws IOException {
    twoHoldings();
    supply("control-positions.csv", "as_of,instrument_id,units\n2025-01-02,ZERO,7\n2025-01-02," + AAPL + ",101\n", 2);
    assertEquals(List.of(), copies());
  }

  @Test
  void methodOneDoesNotSayIt() throws IOException {
    supply("control-cash.csv", Files.readString(dir.resolve("opening-cash.csv")), 1);
    assertEquals(List.of(Code.WRONG_SESSION), validated(ONE).problems().stream().map(Problem::code).toList());
  }

  /**
   * On a day without activity an honest statement repeats the opening book under the new date. It looks like a copy
   * with the date changed, and refusing it would stop every quiet day.
   */
  @Test
  void aQuietDayIsNotACopy() throws IOException {
    supply("activity.csv", Files.readString(dir.resolve("activity.csv")).lines().findFirst().orElseThrow() + "\n", 0);
    for (String kind : List.of("positions", "cash")) {
      supply("control-" + kind + ".csv",
          Files.readString(dir.resolve("opening-" + kind + ".csv")).replace("2025-01-02", "2025-01-03"), 1);
    }
    assertEquals("READY_FOR_REVIEW", assertEvidence("DECLARED", "DECLARED", "MISSING", "UNVERIFIED").get("status").asText());
  }

  /** Two files that hold nothing but the header are the same bytes and both true. */
  @Test
  void aBookOfCashAloneIsNotACopy() throws IOException {
    String none = "as_of,instrument_id,units\n";
    supply("opening-positions.csv", none, 0);
    supply("control-positions.csv", none, 0);
    supply("activity.csv", Files.readString(dir.resolve("activity.csv")).lines().limit(2)
        .reduce("", (a, b) -> a + b + "\n"), 1);
    supply("control-cash.csv", "as_of,currency,amount,basis\n2025-01-03,USD,11000.00,TRADE_DATE\n", 1);
    assertEquals("READY_FOR_REVIEW", report(TWO).get("status").asText());
  }

  /** In the canonical form a statement and the next opening book are the same bytes if both systems are right. */
  @Test
  void theExamplesHoldIdenticalFilesOfTwoSystems() throws IOException {
    Path friday = EXAMPLES.resolve("batches");
    Path monday = EXAMPLES.resolve("batches-next-day");
    assertEquals(-1, Files.mismatch(friday.resolve("control-positions.csv"), monday.resolve("opening-positions.csv")));
    assertEquals(List.of(), validated(TWO, monday).problems());
  }

  @ParameterizedTest
  @ValueSource(strings = {"control-positions.csv", "control-cash.csv"})
  void theSameNameIsStillRefused(String file) throws IOException {
    editBatch(file, b -> b.put("producing_system", "fabricated ORDER system"));
    assertEquals(List.of("Control comes from the same system as the ledger"),
        validated(TWO).problems().stream().map(Problem::message).toList());
  }

  private void twoHoldings() throws IOException {
    supply("opening-positions.csv", "as_of,instrument_id,units\n2025-01-02," + AAPL + ",100\n2025-01-02,ZERO,7\n", 2);
  }

  private List<Problem> copies() {
    return validated(TWO).problems().stream().filter(p -> p.code() == Code.NOT_INDEPENDENT).toList();
  }

  private void assertCopy(String control, String ledger) {
    assertEquals(List.of(new Problem(Code.NOT_INDEPENDENT, control, null, null, null,
        "Holds the same rows as " + ledger + ", which is part of the ledger. A copy cannot check it")), copies());
  }

  private JsonNode assertEvidence(String units, String cash, String valuation, String external) {
    JsonNode r = report(TWO);
    assertEquals(List.of(units, cash, valuation), List.of(r.get("evidence").get("units").asText(),
        r.get("evidence").get("cash").asText(), r.get("evidence").get("external_valuation").asText()));
    assertEquals(external, r.get("external_valuation").asText());
    return r;
  }

  private JsonNode report(Method method) {
    ValidationResult set = validated(method);
    assertEquals(List.of(), set.problems());
    return new BatchSession(method, SourceFile.read(dir.resolve("manifest.json")), set, method.calculate(set), null).report();
  }

  private ValidationResult validated(Method method) {
    return validated(method, dir);
  }

  private static ValidationResult validated(Method method, Path set) {
    return method.validate(SourceFile.read(set.resolve("manifest.json")), InputFiles.in(set), true);
  }
}
