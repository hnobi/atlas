package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Test;

/** B2. A validated batch set runs through to a close report. */
class CloseBatchesTest extends BatchSetTestBase {
  private static final String MSFT = "US5949181045";

  private void addMicrosoft() throws IOException {
    append("instruments.csv", MSFT + ",MSFT,XNAS,USD,USD,2020-01-01,");
    append("prices-opening.csv", MSFT + ",2025-01-02,2025-01-02T16:00:00-05:00,2025-01-02T18:00:00-05:00,USD,10,px-1");
    append("prices-closing.csv", MSFT + ",2025-01-03,2025-01-03T16:00:00-05:00,2025-01-03T18:00:00-05:00,USD,10,px-2");
  }

  /** The files describe the same book as example/book.json, so the Python reference report must come out. */
  @Test
  void exampleSetMatchesTheReferenceReport() throws IOException {
    Outcome r = close();
    assertEquals(0, r.exit(), r.text());
    ObjectNode actual = (ObjectNode) r.json();
    assertEquals("UNVERIFIED", actual.remove("external_valuation").asText());
    assertEquals(sha256(Files.readAllBytes(dir.resolve("manifest.json"))), actual.remove("input_sha256").asText());
    for (String field : List.of("start", "max_weight", "shocks", "build_version")) {
      assertTrue(actual.remove(field) != null, field);
    }
    JsonNode inputs = actual.remove("inputs");
    assertEquals("training-mandate", inputs.get("policy").get("id").asText());
    assertEquals("POSITIONS_ONLY", inputs.get("policy").get("profile").asText());
    assertEquals("XNYS", inputs.get("calendar").get("id").asText());
    assertEquals(11, inputs.get("batches").size());
    assertEquals(JSON.readTree(EXAMPLES.resolve("report.json").toFile()), actual);
  }

  @Test
  void anInvalidSetGivesTheValidationReportAndNoFigures() throws IOException {
    Outcome r = run("close", EXAMPLES.resolve("batches-rejected").resolve("manifest.json").toString());
    assertEquals(2, r.exit());
    assertEquals(List.of("BASIS_MISMATCH", "UNSUPPORTED_ACTION"), r.codes());
    assertEquals(null, r.json().get("closing_gbp"));
  }

  /** The buy needs the deposit first. File order is wrong here, but time order is right. */
  @Test
  void eventsReplayByTimeThenSequenceNotFileOrder() throws IOException {
    String header = "event_id,occurred_at,sequence,type,instrument_id,units,price,fee,amount\n";
    String buy = "buy,2025-01-03T15:15:00Z,10,TRADE," + AAPL + ",50,242,1,\n"; // 12,101 against 10,000 opening
    supply("activity.csv", header + buy + "in,2025-01-03T10:15:00-05:00,9,FLOW,,,,,5000\n", 2);
    replace("control-positions.csv", "110", "150");
    replace("control-cash.csv", "8579.00", "2899");
    assertEquals(0, close().exit(), close().text());
    replace("activity.csv", "-05:00,9,", "-05:00,11,");
    assertEquals(2, close().exit(), "the deposit now arrives after the buy");
  }

  @Test
  void excludedEventsDoNotCountAndStayVisible() throws IOException {
    append("activity.csv", "late,2025-01-03T21:00:01Z,3,FLOW,,,,,999");
    Outcome r = close();
    assertEquals(0, r.exit(), r.text());
    assertEquals("28485.16", r.json().get("closing_gbp").asText());
    assertEquals("AFTER_CLOSING_CLOSE", r.json().get("inputs").get("excluded_events").get(0).get("reason").asText());
  }

  @Test
  void aNewPurchaseNeedsNoOpeningRow() throws IOException {
    addMicrosoft();
    append("activity.csv", "buy," + "2025-01-03T11:00:00-05:00,3,TRADE," + MSFT + ",5,10,0,");
    append("control-positions.csv", "2025-01-03," + MSFT + ",5");
    replace("control-cash.csv", "8579.00", "8529");
    assertEquals(0, close().exit(), close().text());
  }

  /** Not expressible in the stage A JSON format: a holding only one side knows about. */
  @Test
  void aHoldingOnOnlyOneSideBlocks() throws IOException {
    addMicrosoft();
    append("control-positions.csv", "2025-01-03," + MSFT + ",7");
    Outcome r = close();
    assertEquals(1, r.exit(), r.text());
    assertEquals(JSON.readTree("{\"kind\":\"UNITS\",\"id\":\"" + MSFT + "\",\"expected\":null,\"reported\":\"7\"}"),
        r.json().get("exceptions").get(0));
    copyAgain();
    supply("control-positions.csv", "as_of,instrument_id,units\n", 0);
    r = close();
    assertEquals(1, r.exit());
    assertEquals(JSON.readTree("{\"kind\":\"UNITS\",\"id\":\"" + AAPL + "\",\"expected\":\"110\",\"reported\":null}"),
        r.json().get("exceptions").get(0));
  }

  @Test
  void anOversellFoundInReplayIsInvalid() throws IOException {
    replace("activity.csv", ",10,242,1,", ",-101,242,1,");
    Outcome r = close();
    assertEquals(2, r.exit());
    assertEquals("INVALID", r.json().get("status").asText());
  }

  /** The worked comparison in docs/02-data.md section 8: Atlas is 5.00 above an external 28,480.16. */
  @Test
  void aFivePoundValuationGapBlocksThoughQuantitiesAgree() throws IOException {
    Outcome r = run("close", EXAMPLES.resolve("batches-valuation-break").resolve("manifest.json").toString());
    assertEquals(1, r.exit(), r.text());
    assertEquals("BLOCKED", r.json().get("status").asText());
    assertEquals("PROVISIONAL", r.json().get("risk_status").asText());
    assertEquals("BREAK", r.json().get("external_valuation").asText());
    JsonNode e = r.json().get("exceptions");
    assertEquals(3, e.size(), r.text());
    assertEquals(JSON.readTree("""
        {"kind":"VALUATION","measure":"BOOK_VALUE","atlas_gbp":"28485.16","external_gbp":"28480.16",
         "difference_gbp":"5.00","mark_attribution":"UNAVAILABLE"}"""), e.get(0));
    assertEquals("PNL", e.get(1).get("measure").asText());
    assertEquals("WEIGHT", e.get(2).get("kind").asText());
  }

  @Test
  void aPennyIsToleratedAndTwoAreNot() throws IOException {
    supplyValuation("2025-01-03,28485.17,805.84,-11.92,p1,ext-1");
    Outcome r = close();
    assertEquals(0, r.exit(), r.text());
    assertEquals("VERIFIED", r.json().get("external_valuation").asText());
    replace("valuation.csv", "28485.17", "28485.18");
    assertEquals("BREAK", close().json().get("external_valuation").asText());
    replace("valuation.csv", "28485.18,805.84", "28485.16,805.82");
    r = close();
    assertEquals(1, r.exit());
    assertEquals("NET_FLOW", r.json().get("exceptions").get(0).get("measure").asText());
  }

  @Test
  void theLimitComesFromThePolicyFile() throws IOException {
    editPolicy(p -> p.put("max_weight", "0.80").put("version", "2"));
    Outcome r = close();
    assertEquals("CLEAR", r.json().get("risk_status").asText());
    assertEquals("0.80", r.json().get("max_weight").asText());
    assertEquals("2", r.json().get("inputs").get("policy").get("version").asText());
  }
}
