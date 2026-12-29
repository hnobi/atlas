package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B2. Each session's opening book must be the previous session's verified close. */
class ReplayTest extends BatchSetTestBase {
  @TempDir Path nextDay;

  private interface Edit {
    void run() throws IOException;
  }

  @BeforeEach
  void copyNextDay() throws IOException {
    try (Stream<Path> files = Files.list(EXAMPLES.resolve("batches-next-day"))) {
      for (Path f : files.toList()) {
        Files.copy(f, nextDay.resolve(f.getFileName()));
      }
    }
  }

  /** The shared helpers act on dir, so point it at the second session while editing that one. */
  private void onNextDay(Edit edit) throws IOException {
    Path first = dir;
    dir = nextDay;
    try {
      edit.run();
    } finally {
      dir = first;
    }
  }

  private Outcome replay() throws IOException {
    return run("replay", dir.resolve("manifest.json").toString(), nextDay.resolve("manifest.json").toString());
  }

  private static JsonNode report(Outcome r, int day) {
    return r.json().get("sessions").get(day).get("report");
  }

  private static JsonNode onlyOpeningBreak(Outcome r) {
    assertEquals(1, r.exit(), r.text());
    JsonNode second = report(r, 1);
    assertEquals("BLOCKED", second.get("status").asText());
    assertEquals("BREAK", second.get("inputs").get("opening_book").asText());
    assertEquals(1, second.get("exceptions").size(), r.text());
    return second.get("exceptions").get(0);
  }

  @Test
  void aMatchingOpeningBookIsVerifiedAcrossAWeekend() throws IOException {
    Outcome r = replay();
    assertEquals(0, r.exit(), r.text());
    assertEquals("READY_FOR_REVIEW", r.json().get("status").asText());
    assertEquals(2, r.json().get("sessions_requested").asInt());
    assertEquals(2, r.json().get("sessions_ready").asInt());
    assertEquals("UNVERIFIED", report(r, 0).get("inputs").get("opening_book").asText(), "nothing precedes it");
    assertEquals("VERIFIED", report(r, 1).get("inputs").get("opening_book").asText());
    assertEquals(report(r, 0).get("closing_gbp"), report(r, 1).get("opening_gbp"));
  }

  @Test
  void aSingleCloseCannotClaimAVerifiedOpening() throws IOException {
    assertEquals("UNVERIFIED", close().json().get("inputs").get("opening_book").asText());
  }

  /** The control is adjusted to match, so only the comparison with the previous close can notice. */
  @Test
  void changedOpeningUnitsOrCashBlock() throws IOException {
    onNextDay(() -> {
      replace("opening-positions.csv", ",110", ",111");
      replace("control-positions.csv", ",100", ",101");
    });
    assertEquals(JSON.readTree("{\"kind\":\"OPENING\",\"item\":\"UNITS\",\"id\":\"" + AAPL
        + "\",\"previous_close\":\"110\",\"opening\":\"111\"}"), onlyOpeningBreak(replay()));
    onNextDay(() -> {
      replace("opening-positions.csv", ",111", ",110");
      replace("control-positions.csv", ",101", ",100");
      replace("opening-cash.csv", "8579.00", "8579.01");
      replace("control-cash.csv", "10988.00", "10988.01");
    });
    JsonNode e = onlyOpeningBreak(replay());
    assertEquals("CASH", e.get("item").asText());
    assertEquals("8579.01", e.get("opening").asText());
  }

  @Test
  void aHoldingDroppedOvernightBlocks() throws IOException {
    onNextDay(() -> {
      supply("opening-positions.csv", "as_of,instrument_id,units\n", 0);
      supply("control-positions.csv", "as_of,instrument_id,units\n", 0);
      supply("activity.csv", Files.readString(dir.resolve("activity.csv")).lines().findFirst().orElseThrow() + "\n", 0);
      replace("control-cash.csv", "10988.00", "8579.00");
    });
    JsonNode e = onlyOpeningBreak(replay());
    assertEquals("110", e.get("previous_close").asText());
    assertEquals("0", e.get("opening").asText());
  }

  /** A mark revised overnight would move value between two reports without being anyone's profit. */
  @Test
  void aRevisedOpeningPriceOrRateBlocks() throws IOException {
    onNextDay(() -> replace("prices-opening.csv", "243.36", "243.37"));
    JsonNode e = onlyOpeningBreak(replay());
    assertEquals("PRICE", e.get("item").asText());
    assertEquals("243.36", e.get("previous_close").asText());
    onNextDay(() -> {
      replace("prices-opening.csv", "243.37", "243.36");
      replace("fx-opening.csv", "0.82993", "0.82994");
    });
    assertEquals("GBP_PER_EUR", onlyOpeningBreak(replay()).get("item").asText());
  }

  @Test
  void aBlockedOrInvalidSessionBlocksTheNext() throws IOException {
    replace("control-positions.csv", ",110", ",109");
    Outcome r = replay();
    assertEquals(JSON.readTree("{\"kind\":\"PREVIOUS_CLOSE\",\"reason\":\"NOT_VERIFIED\"}"), onlyOpeningBreak(r));
    assertEquals(0, r.json().get("sessions_ready").asInt());

    replace("control-positions.csv", ",109", ",-1");
    r = replay();
    assertEquals(2, r.exit());
    assertEquals("INVALID", r.json().get("status").asText());
    assertEquals("INVALID", report(r, 0).get("status").asText());
    assertEquals("NOT_VERIFIED", report(r, 1).get("exceptions").get(0).get("reason").asText());
  }

  @Test
  void aRiskBreachAloneDoesNotStopTheNextSession() throws IOException {
    Outcome r = replay();
    assertEquals("BREACH", report(r, 0).get("risk_status").asText());
    assertEquals("CLEAR", report(r, 1).get("risk_status").asText());
  }

  @Test
  void sessionsMustFollowOnFromEachOther() throws IOException {
    String first = dir.resolve("manifest.json").toString();
    Outcome r = run("replay", first, first);
    assertEquals(1, r.exit());
    assertEquals("SESSION_GAP", report(r, 1).get("exceptions").get(0).get("reason").asText());
  }

  @Test
  void refusesToMixBooksAndNeedsTwoSessions() throws IOException {
    onNextDay(() -> {
      editPolicy(p -> p.put("organisation", "Other"));
      editManifest(m -> {
        m.put("organisation", "Other");
        m.get("batches").forEach(b -> ((ObjectNode) b).put("organisation", "Other"));
      });
      assertEquals(0, close().exit(), "valid on its own");
    });
    Outcome r = replay();
    assertEquals(2, r.exit());
    assertEquals(null, r.json().get("sessions"));
    assertEquals(2, run("replay", dir.resolve("manifest.json").toString()).exit());
  }

  @Test
  void anUnreadableManifestIsReportedInItsPlace() throws IOException {
    Outcome r = run("replay", dir.resolve("absent.json").toString(), nextDay.resolve("manifest.json").toString());
    assertEquals(2, r.exit());
    assertEquals("INVALID", report(r, 0).get("status").asText());
    assertEquals("BLOCKED", report(r, 1).get("status").asText());
  }
}
