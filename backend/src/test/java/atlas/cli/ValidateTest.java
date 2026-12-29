package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** B1. Each test starts from the accepted fabricated set and changes one thing. */
class ValidateTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path EXAMPLES = Path.of("..", "example");
  private static final String AAPL = "US0378331005";

  @TempDir Path dir;

  private record Outcome(int exit, JsonNode json, String text) {
    List<String> codes() {
      List<String> codes = new ArrayList<>();
      json.get("errors").forEach(e -> codes.add(e.get("code").asText()));
      return codes;
    }

    JsonNode onlyError() {
      assertEquals(1, json.get("errors").size(), text);
      return json.get("errors").get(0);
    }
  }

  @BeforeEach
  void copyAcceptedSet() throws IOException {
    try (Stream<Path> files = Files.list(EXAMPLES.resolve("batches"))) {
      for (Path f : files.toList()) {
        Files.copy(f, dir.resolve(f.getFileName()));
      }
    }
  }

  private static Outcome run(String... args) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int exit = Main.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    String text = out.toString(StandardCharsets.UTF_8);
    return new Outcome(exit, JSON.readTree(text), text);
  }

  private Outcome validate() throws IOException {
    return run("validate", dir.resolve("manifest.json").toString());
  }

  private static String sha256(byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  private void editManifest(Consumer<ObjectNode> change) throws IOException {
    Path path = dir.resolve("manifest.json");
    ObjectNode manifest = (ObjectNode) JSON.readTree(path.toFile());
    change.accept(manifest);
    JSON.writeValue(path.toFile(), manifest);
  }

  private static ObjectNode batch(ObjectNode manifest, String file) {
    for (JsonNode b : manifest.get("batches")) {
      if (b.get("file").asText().equals(file)) {
        return (ObjectNode) b;
      }
    }
    throw new AssertionError(file);
  }

  private void editBatch(String file, Consumer<ObjectNode> change) throws IOException {
    editManifest(m -> change.accept(batch(m, file)));
  }

  /** Replaces a file and attests the new content, as an honest source would. */
  private void supply(String file, String text, int rows) throws IOException {
    Files.writeString(dir.resolve(file), text);
    editBatch(file, b -> b.put("sha256", sha256(text.getBytes(StandardCharsets.UTF_8))).put("row_count", rows));
  }

  private void replace(String file, String from, String to) throws IOException {
    String text = Files.readString(dir.resolve(file));
    assertTrue(text.contains(from), from);
    String changed = text.replace(from, to);
    supply(file, changed, (int) changed.lines().count() - 1);
  }

  private void append(String file, String row) throws IOException {
    String text = Files.readString(dir.resolve(file)) + row + "\n";
    supply(file, text, (int) text.lines().count() - 1);
  }

  private static void assertError(JsonNode e, String code, String file, Integer row, Integer line, String column) {
    assertEquals(code, e.get("code").asText(), e.toString());
    assertEquals(file, e.get("file").asText());
    assertEquals(JSON.valueToTree(row), e.get("row"));
    assertEquals(JSON.valueToTree(line), e.get("line"));
    assertEquals(JSON.valueToTree(column), e.get("column"));
  }

  @Test
  void acceptedSetReconcilesEveryRowCount() throws IOException {
    Outcome r = validate();
    assertEquals(0, r.exit(), r.text());
    assertEquals("ACCEPTED", r.json().get("status").asText());
    assertEquals("2025-01-02T21:00:00Z", r.json().get("opening_close").asText());
    assertEquals("2025-01-03T21:00:00Z", r.json().get("closing_close").asText());
    assertEquals(sha256(Files.readAllBytes(dir.resolve("manifest.json"))), r.json().get("manifest_sha256").asText());
    int rows = 0;
    for (JsonNode b : r.json().get("batches")) {
      assertEquals(b.get("rows_declared"), b.get("rows_read"));
      assertEquals(b.get("rows_read"), b.get("rows_accepted"));
      assertEquals(0, b.get("rows_rejected").asInt());
      rows += b.get("rows_read").asInt();
    }
    assertEquals(13, rows); // Counted with Python's csv module across the eleven files.
  }

  /** The B1 demonstration, on the files shipped in example/batches-rejected. */
  @Test
  void rejectsMixedBasisAndAnUnsupportedActionAtTheirExactRows() throws IOException {
    Outcome r = run("validate", EXAMPLES.resolve("batches-rejected").resolve("manifest.json").toString());
    assertEquals(2, r.exit());
    assertEquals("INVALID", r.json().get("status").asText());
    assertEquals(2, r.json().get("errors").size(), r.text());
    assertError(r.json().get("errors").get(0), "BASIS_MISMATCH", "control-cash.csv", 1, 2, "basis");
    assertError(r.json().get("errors").get(1), "UNSUPPORTED_ACTION", "actions.csv", 1, 2, "action_type");
  }

  @Test
  void everyRejectedRowIsListedAndCountsStillAddUp() throws IOException {
    supply("activity.csv", """
        event_id,occurred_at,sequence,type,instrument_id,units,price,fee,amount
        ok,2025-01-03T09:00:00-05:00,1,FLOW,,,,,1000
        bad-1,2025-01-03T10:00:00-05:00,2,TRADE,US0378331005,0,-1,1,
        short,2025-01-03T10:01:00-05:00,3
        "bad
        2",2025-01-03T10:02:00-05:00,4,FLOW,,,,,5
        ok,2025-01-03T10:03:00-05:00,5,FLOW,,,,,1000
        """, 5);
    Outcome r = validate();
    assertEquals(2, r.exit());
    JsonNode b = r.json().get("batches").get(3);
    assertEquals("ACTIVITY", b.get("role").asText());
    assertEquals(List.of(5, 1, 4), List.of(b.get("rows_read").asInt(), b.get("rows_accepted").asInt(),
        b.get("rows_rejected").asInt()));
    JsonNode e = r.json().get("errors");
    assertEquals(5, e.size(), r.text());
    assertError(e.get(0), "INVALID_VALUE", "activity.csv", 2, 3, "units");
    assertError(e.get(1), "INVALID_VALUE", "activity.csv", 2, 3, "price");
    assertError(e.get(2), "WRONG_FIELD_COUNT", "activity.csv", 3, 4, null);
    assertError(e.get(3), "INVALID_VALUE", "activity.csv", 4, 5, "event_id");
    assertError(e.get(4), "DUPLICATE", "activity.csv", 5, 7, "event_id"); // A quoted newline shifts lines.
  }

  @Test
  void errorsDoNotRepeatPrivateValuesAndPreviewIsOptIn() throws IOException {
    replace("control-cash.csv", "8579.00", "8,579.00".replace(",", "_"));
    assertFalse(validate().text().contains("8_579"));
    Outcome r = run("validate", "--preview", dir.resolve("manifest.json").toString());
    JsonNode row = r.json().get("batches").get(5).get("preview").get(0);
    assertEquals("8_579.00", row.get("values").get("amount").asText());
    assertEquals(1, row.get("row").asInt());
    assertEquals("amount", row.get("error_columns").get(0).asText());
  }

  @ParameterizedTest
  @CsvSource({
      "exported_at, 2025-01-04T02:00:01Z, INVALID_VALUE",
      "received_at, 2025-01-04T08:00:01Z, AFTER_CUTOFF",
      "sha256, 0000000000000000000000000000000000000000000000000000000000000000, CHECKSUM_MISMATCH",
      "mapping_version, acme-1, UNSUPPORTED_MAPPING",
      "coverage, PARTIAL, INCOMPLETE_COVERAGE",
      "organisation, Other, WRONG_BOOK",
      "book, Other, WRONG_BOOK",
      "producing_system, fabricated ORDER system, NOT_INDEPENDENT"})
  void refusesUntrustworthyProvenance(String field, String value, String code) throws IOException {
    editBatch("control-cash.csv", b -> b.put(field, value));
    assertEquals(List.of(code), validate().codes());
  }

  @Test
  void rowCountMustMatchTheDeclaration() throws IOException {
    editBatch("activity.csv", b -> b.put("row_count", 3));
    assertError(validate().onlyError(), "ROW_COUNT_MISMATCH", "activity.csv", null, null, null);
  }

  @Test
  void anEmptyActivityFileIsFineButAMissingOneIsNot() throws IOException {
    String header = Files.readString(dir.resolve("activity.csv")).lines().findFirst().orElseThrow() + "\n";
    supply("activity.csv", header, 0);
    assertEquals(0, validate().exit());
    editManifest(m -> ((ArrayNode) m.get("batches")).remove(3));
    assertEquals(List.of("MISSING_BATCH"), validate().codes());
  }

  @Test
  void actionCoverageIsRequiredEvenOnAQuietDay() throws IOException {
    editManifest(m -> ((ArrayNode) m.get("batches")).remove(10));
    assertEquals(List.of("MISSING_BATCH"), validate().codes());
  }

  @Test
  void refusesARepeatedBatchAndFilesOutsideTheFolder() throws IOException {
    editManifest(m -> ((ArrayNode) m.get("batches")).add(batch(m, "activity.csv").deepCopy()));
    assertEquals(List.of("DUPLICATE_BATCH"), validate().codes());
    copyAgain();
    for (String name : new String[] {"../secret.csv", "/etc/hosts", "absent.csv"}) {
      copyAgain();
      editBatch("actions.csv", b -> b.put("file", name));
      assertEquals(List.of("UNREADABLE_FILE"), validate().codes(), name);
    }
    copyAgain();
    Path outside = Files.createTempFile("atlas", ".csv");
    Files.delete(dir.resolve("actions.csv"));
    Files.createSymbolicLink(dir.resolve("actions.csv"), outside);
    assertEquals(List.of("UNREADABLE_FILE"), validate().codes());
    Files.delete(outside);
  }

  private void copyAgain() throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      for (Path f : files.toList()) {
        Files.delete(f);
      }
    }
    copyAcceptedSet();
  }

  @Test
  void headerMustHoldExactlyTheContractColumnsInAnyOrder() throws IOException {
    supply("control-cash.csv", "basis,amount,currency,as_of\nTRADE_DATE,8579,USD,2025-01-03\n", 1);
    assertEquals(0, validate().exit());
    supply("control-cash.csv", "as_of,currency,amount,basis,note\n2025-01-03,USD,1,TRADE_DATE,x\n", 1);
    assertEquals("INVALID_HEADER", validate().onlyError().get("code").asText());
    supply("control-cash.csv", "as_of,currency,amount,amount\n2025-01-03,USD,1,1\n", 1);
    assertEquals("INVALID_HEADER", validate().onlyError().get("code").asText());
    supply("control-cash.csv", "as_of,currency,amount\n2025-01-03,USD,1\n", 1);
    assertEquals("INVALID_HEADER", validate().onlyError().get("code").asText());
    supply("control-cash.csv", "", 0);
    assertEquals("INVALID_HEADER", validate().onlyError().get("code").asText());
    supply("control-cash.csv", "as_of,currency,amount,basis\n\"2025", 1);
    assertError(validate().onlyError(), "INVALID_CSV", "control-cash.csv", null, 2, null);
  }

  @ParameterizedTest
  @CsvSource({
      // file, from, to, code, column
      "opening-positions.csv, ',100', ',-1', INVALID_VALUE, units",
      "opening-positions.csv, ',100', ',1e2', INVALID_VALUE, units",
      "opening-positions.csv, 2025-01-02, 2025-01-03, WRONG_SESSION, as_of",
      "opening-positions.csv, US0378331005, UNKNOWN, UNKNOWN_INSTRUMENT, instrument_id",
      "opening-cash.csv, USD, GBP, UNSUPPORTED_VALUE, currency",
      "opening-cash.csv, 10000.00, -1, INVALID_VALUE, amount",
      "instruments.csv, 'USD,USD', 'USD,USX', UNSUPPORTED_VALUE, price_unit",
      "activity.csv, FLOW, SPLIT, UNSUPPORTED_VALUE, type",
      "activity.csv, ',,,,,1000', ',,,,1,1000', UNEXPECTED_VALUE, fee",
      "activity.csv, ',242,1,', ',242,,', INVALID_VALUE, fee",
      "activity.csv, ',242,1,', ',0,1,', INVALID_VALUE, price",
      "activity.csv, '10:15:00-05:00', '10:15:00', INVALID_VALUE, occurred_at",
      "activity.csv, '2025-01-03T10:15:00-05:00', '2025-01-05T10:15:00-05:00', FUTURE_EVENT, occurred_at",
      "prices-closing.csv, 243.36, 0, INVALID_VALUE, raw_close",
      "prices-closing.csv, '2025-01-03T16:00', '2025-01-02T16:00', STALE_OBSERVATION, observed_at",
      "prices-closing.csv, '2025-01-03T16:00', '2025-01-03T15:59', STALE_OBSERVATION, observed_at",
      "prices-closing.csv, '2025-01-03T18:00', '2025-01-04T18:00', AFTER_CUTOFF, available_at",
      "prices-closing.csv, '2025-01-03T18:00', '2025-01-03T15:00', INVALID_VALUE, available_at",
      "fx-closing.csv, 0.82993, 0, INVALID_VALUE, rate"})
  void refusesABadCell(String file, String from, String to, String code, String column) throws IOException {
    replace(file, from, to);
    JsonNode e = validate().onlyError();
    assertEquals(code, e.get("code").asText(), e.toString());
    assertEquals(file, e.get("file").asText());
    assertEquals(column, e.get("column").asText());
  }

  @Test
  void refusesFxThatIsStaleRepeatedOrAbsent() throws IOException {
    replace("fx-closing.csv", "2025-01-03T14:15", "2025-01-02T14:15");
    assertEquals(List.of("STALE_OBSERVATION", "STALE_OBSERVATION"), validate().codes());
    copyAgain();
    replace("fx-closing.csv", "EUR,GBP", "EUR,USD");
    assertEquals(List.of("DUPLICATE", "MISSING_FX"), validate().codes());
    copyAgain();
    replace("fx-closing.csv", "EUR,GBP", "USD,GBP");
    assertEquals(List.of("UNSUPPORTED_VALUE", "MISSING_FX"), validate().codes());
  }

  @Test
  void everyInstrumentInTheBookNeedsBothPrices() throws IOException {
    append("instruments.csv", "US5949181045,MSFT,XNAS,USD,USD,2020-01-01,");
    assertEquals(0, validate().exit(), "an unused instrument needs no price");
    append("control-positions.csv", "2025-01-03,US5949181045,1");
    assertEquals(List.of("MISSING_PRICE", "MISSING_PRICE"), validate().codes());
  }

  @Test
  void refusesRepeatedKeys() throws IOException {
    append("control-positions.csv", "2025-01-03," + AAPL + ",110");
    assertError(validate().onlyError(), "DUPLICATE", "control-positions.csv", 2, 3, "instrument_id");
    copyAgain();
    append("control-cash.csv", "2025-01-03,USD,1,TRADE_DATE");
    assertError(validate().onlyError(), "DUPLICATE", "control-cash.csv", 2, 3, "currency");
    copyAgain();
    supply("control-cash.csv", "as_of,currency,amount,basis\n", 0);
    assertEquals("MISSING_CASH", validate().onlyError().get("code").asText());
  }

  @Test
  void eventsAtTheSameInstantNeedDifferentSequences() throws IOException {
    append("activity.csv", "flow-2,2025-01-03T15:15:00Z,2,FLOW,,,,,1");
    assertError(validate().onlyError(), "AMBIGUOUS_ORDER", "activity.csv", 3, 4, "sequence");
  }

  /** The window is (opening close, closing close]. Events outside it are kept visible, not dropped. */
  @Test
  void eventsOutsideTheWindowAreListed() throws IOException {
    append("activity.csv", "at-open,2025-01-02T21:00:00Z,3,FLOW,,,,,1");
    append("activity.csv", "at-close,2025-01-03T21:00:00Z,4,FLOW,,,,,1");
    append("activity.csv", "late,2025-01-03T21:00:00.001Z,5,FLOW,,,,,1");
    Outcome r = validate();
    assertEquals(0, r.exit(), r.text());
    assertEquals(JSON.readTree("""
        [{"file":"activity.csv","row":3,"line":4,"reason":"AT_OR_BEFORE_OPENING_CLOSE"},
         {"file":"activity.csv","row":5,"line":6,"reason":"AFTER_CLOSING_CLOSE"}]"""),
        r.json().get("excluded_events"));
  }

  @Test
  void dividendNoticesAndIncomeMustPairUp() throws IOException {
    append("actions.csv", "2025-01-03," + AAPL + ",CASH_DIVIDEND,ca-1");
    assertError(validate().onlyError(), "UNMATCHED_DIVIDEND", "actions.csv", 1, 2, "instrument_id");
    append("activity.csv", "div,2025-01-03T12:00:00-05:00,3,INCOME," + AAPL + ",,,,5");
    assertEquals(0, validate().exit());
    append("activity.csv", "div-again,2025-01-03T12:00:01-05:00,4,INCOME," + AAPL + ",,,,5");
    assertError(validate().onlyError(), "UNMATCHED_INCOME", "activity.csv", 4, 5, "instrument_id");
  }

  @Test
  void actionsOnInstrumentsOutsideTheBookDoNotBlockIt() throws IOException {
    append("instruments.csv", "US5949181045,MSFT,XNAS,USD,USD,2020-01-01,");
    append("actions.csv", "2025-01-03,US5949181045,SPLIT,ca-1");
    assertEquals(0, validate().exit());
  }

  @Test
  void instrumentVersionsMustBeUnambiguousAndEffective() throws IOException {
    replace("instruments.csv", "2020-01-01,", "2020-01-01,2025-01-02");
    append("instruments.csv", AAPL + ",AAPL,XNAS,USD,USD,2025-01-03,");
    assertEquals(0, validate().exit(), "back-to-back versions are fine");
    copyAgain();
    append("instruments.csv", AAPL + ",AAPL,XNAS,USD,USD,2025-01-03,");
    assertError(validate().onlyError(), "AMBIGUOUS_INSTRUMENT", "instruments.csv", 2, 3, "instrument_id");
    copyAgain();
    append("instruments.csv", "OTHER,AAPL,XNYS,USD,USD,2020-01-01,");
    assertError(validate().onlyError(), "AMBIGUOUS_INSTRUMENT", "instruments.csv", 2, 3, "symbol");
    copyAgain();
    replace("instruments.csv", "2020-01-01,", "2025-01-03,");
    assertEquals(List.of("UNKNOWN_INSTRUMENT", "UNKNOWN_INSTRUMENT"), validate().codes()); // position and price
  }

  @Test
  void datesMustBeConsecutiveSessionsOfThePinnedCalendar() throws IOException {
    editManifest(m -> m.put("closing_session", "2025-01-06"));
    assertInvalidManifest();
    copyAgain();
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-03T20:59:59Z"));
    assertInvalidManifest();
    copyAgain();
    editManifest(m -> ((ObjectNode) m.get("calendar")).put("sha256", "0".repeat(64)));
    assertInvalidManifest();
    copyAgain();
    editManifest(m -> m.put("override", true));
    assertInvalidManifest();
  }

  private void assertInvalidManifest() throws IOException {
    Outcome r = validate();
    assertEquals(2, r.exit(), r.text());
    assertEquals("INVALID", r.json().get("status").asText());
    assertFalse(r.json().get("reason").asText().isBlank());
  }

  @Test
  void anExternalValuationIsOptionalButCheckedWhenSupplied() throws IOException {
    String header = "session_date,book_value_gbp,net_flow_gbp,pnl_gbp,policy_id,source_id\n";
    Files.writeString(dir.resolve("valuation.csv"), "");
    editManifest(m -> {
      ObjectNode b = batch(m, "control-cash.csv").deepCopy();
      ((ArrayNode) m.get("batches")).add(b.put("role", "EXTERNAL_VALUATION").put("file", "valuation.csv"));
    });
    supply("valuation.csv", header + "2025-01-03,28480.16,805.84,-16.91,p1,ext-1\n", 1);
    assertEquals(0, validate().exit());
    supply("valuation.csv", header + "2025-01-03,28480.16,805.84,,p1,ext-1\n", 1);
    assertError(validate().onlyError(), "INVALID_VALUE", "valuation.csv", 1, 2, "pnl_gbp");
  }
}
