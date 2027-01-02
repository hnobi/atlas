package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import atlas.adapters.ReviewStore.ReviewEvent;
import atlas.adapters.RunStore;
import atlas.application.Method;
import atlas.application.Methods;
import atlas.application.RunService;
import atlas.ingestion.InputFiles;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.PublishedReport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** F5 and F6. Runs of method 2 that went through the database, of a book that uses it. */
class StoredMethodTwoIT extends ApiTestBase {
  private static final Method TWO = Methods.RELEASED.choose(2);

  @Test
  void aStoredRunWithAFeeIsReadCheckedAndPublished() throws Exception {
    String activity = Files.readString(dir.resolve("activity.csv"))
        + "custody,2025-01-03T11:00:00-05:00,3,FEE,,,,,-5.00\nout-1,2025-01-03T12:00:00-05:00,4,FLOW,,,,,-4000\n";
    supply("activity.csv", activity, 4);
    replace("control-cash.csv", "8579.00", "4574.00");

    // While the book uses method 1, the set is refused and nothing is stored.
    assertEquals(List.of("UNSUPPORTED_VALUE"), atlas("submit", dir.resolve("manifest.json").toString()).codes());
    assertEquals(0, count("run"));

    useMethodTwo("2025-01-03");
    RunService next = new RunService(Database.from(environment));
    UUID run = next.submit(dir.resolve("manifest.json"), d -> { }).run().runId();
    next.work("test");
    assertTrue(next.recheck(run).matches());

    JsonNode shown = analyst.get(runPath(run.toString())).json();
    assertEquals(List.of("2", "-15.94", "READY_FOR_REVIEW"),
        List.of(shown.get("method").asText(), shown.get("pnl").asText(), shown.get("data").asText()));
    assertEquals("[{\"eventId\":\"out-1\",\"amountUsd\":\"-4000\",\"openingPct\":\"-11.63\",\"currency\":\"USD\",\"amount\":\"-4000\"}]",
        shown.get("largeFlows").toString());
    JsonNode drivers = analyst.get(runPath(run.toString()) + "/drivers").json();
    assertEquals(List.of("-4.84", "0.00", "0.00"), List.of(drivers.get("fees").asText(),
        drivers.get("interest").asText(), drivers.get("taxes").asText()));

    String page = published(run);
    assertTrue(page.contains("<strong>Large flow.</strong> out-1 moves USD −4,000.00, which is −11.63% of the opening value."), page);
    assertTrue(page.contains("<tr><th>Fees</th><td class=\"n\">−4.84</td></tr>"), page);
  }

  /** F6. The level is stored with the run and follows it to the API and the published page. */
  @Test
  void aStoredRunKeepsWhatItsChecksRestOn() throws Exception {
    supplyValuation("2025-01-03,28485.16,805.84,-11.91,p1,ext");
    editBatch("valuation.csv", b -> b.put("producing_system", "Fabricated price file"));
    editPolicy(p -> p.put("version", "2"));
    assertEquals(0, atlas("register-policy", ORGANISATION, BOOK, dir.resolve("policy.json").toString()).exit());
    useMethodTwo("2025-01-03");
    RunService next = new RunService(Database.from(environment));
    UUID run = next.submit(dir.resolve("manifest.json"), d -> { }).run().runId();
    next.work("test");
    assertTrue(next.recheck(run).matches());
    JsonNode shown = analyst.get(runPath(run.toString())).json();
    assertEquals("{\"units\":\"DECLARED\",\"cash\":\"DECLARED\",\"externalValuation\":\"SHARED_SOURCE\"}",
        shown.get("evidence").toString());
    assertEquals("UNVERIFIED", shown.get("externalValuation").asText());
    assertEquals("{\"opening\":\"PT7H45M\",\"openingText\":\"7 hours 45 minutes before the close\",\"closing\":\"PT7H45M\","
        + "\"closingText\":\"7 hours 45 minutes before the close\"}", shown.get("rateGap").toString());
    assertEquals("0.00", analyst.get(runPath(run.toString()) + "/drivers").json().get("residual").asText());
    String page = published(run);
    assertTrue(page.contains("<strong>External valuation not independent.</strong>"), page);
    assertFalse(page.contains("No independent valuation"), page);
    assertFalse(page.contains("Unexplained"), page);
    assertTrue(page.contains("Arithmetic check: the lines add up to the P&amp;L with £0.00 left over."), page);
    assertTrue(page.contains("<th>Rates fixed, closing session</th><td>7 hours 45 minutes before the close</td>"), page);
    assertTrue(page.contains("<th>Units</th><td>Agrees. Independence is declared by the sender and not confirmed</td>"), page);
  }

  private String published(UUID run) throws Exception {
    ValidationResult set = TWO.validate(SourceFile.read(dir.resolve("manifest.json")), InputFiles.in(dir), false);
    PublishedReport report = Database.from(environment).inTransaction(c -> PublishedReport.write(set,
        TWO.calculate(set), RunStore.run(c, UUID.fromString(bookId), run).orElseThrow(), List.of(
            new ReviewEvent(UUID.randomUUID(), "APPROVE", "rita", "Seen", List.of(), OffsetDateTime.now())),
        RunStore.result(c, run).orElseThrow().report(), List.of()));
    return new String(report.html().content(), StandardCharsets.UTF_8);
  }

  @Test
  void aRunOfMethodOneListsNoLargeFlow() throws Exception {
    replace("activity.csv", ",1000\n", ",9000\n");
    replace("control-cash.csv", "8579.00", "16579.00");
    String path = runPath(calculated(dir));
    assertTrue(analyst.get(path).json().get("largeFlows").isEmpty());
    assertFalse(analyst.get(path).json().has("evidence") || analyst.get(path).json().has("rateGap"));
    assertFalse(analyst.get(path + "/drivers").json().has("taxes"));
    assertEquals(List.of("MARKET", "EXECUTION", "INCOME", "FEES", "CURRENCY"), analyst.get(path + "/bridge").json()
        .get("drivers").findValuesAsText("name"));
  }

  /** The statement of cash was written a second before the close it describes. */
  @Test
  void anImportIsJudgedByTheMethodOfItsSession() throws Exception {
    editBatch("control-cash.csv", b -> b.put("exported_at", "2025-01-03T20:59:59Z"));
    assertEquals(200, operations.preview(dir).status());
    ObjectNode waiting = imported(dir);
    useMethodTwo("2025-01-03");
    assertEquals(List.of("EXPORTED_TOO_EARLY"), operations.preview(dir).json().findValuesAsText("code"));
    refused(422, "EXPORTED_TOO_EARLY", operations.upload(key(), dir));
    refused(422, "EXPORTED_TOO_EARLY", analyst.submit(key(), waiting));
    assertEquals(0, count("run"));

    editBatch("control-cash.csv", b -> b.put("exported_at", "2025-01-03T21:00:00Z"));
    assertEquals(2, analyst.get(runPath(calculated(dir))).json().get("method").asInt());
  }

  /** Method 1 refuses a policy with this setting, so no import could use it from its first day on. */
  @Test
  void aThresholdCannotBeRegisteredForSessionsOfMethodOne() throws Exception {
    editPolicy(p -> p.put("version", "2").put("large_flow", "0.05"));
    Outcome refused = atlas("register-policy", ORGANISATION, BOOK, dir.resolve("policy.json").toString());
    assertEquals(2, refused.exit(), refused.text());
    assertTrue(refused.text().contains("large_flow"), refused.text());

    useMethodTwo("2025-01-06");
    assertEquals(2, atlas("register-policy", ORGANISATION, BOOK, dir.resolve("policy.json").toString()).exit());
    editPolicy(p -> p.put("effective_from", "2025-01-06"));
    assertEquals(0, atlas("register-policy", ORGANISATION, BOOK, dir.resolve("policy.json").toString()).exit());
  }
}
