package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import atlas.adapters.ReviewStore;
import atlas.adapters.RunStore;
import atlas.adapters.SourceStore;
import atlas.application.Methods;
import atlas.ingestion.InputFiles;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.PublishedReport;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** F4. What the source declares about time stays apart from what Atlas recorded, everywhere and for ever. */
class TimingIT extends ApiTestBase {
  private Session reviewer;

  @BeforeEach
  void signInReviewer() throws Exception {
    grant("rita", "REVIEWER");
    reviewer = new Session("rita");
  }

  private JsonNode timing(String run) throws Exception {
    return analyst.get(runPath(run)).json().get("timing");
  }

  private void setCutoff(Instant cutoff) throws Exception {
    editManifest(m -> m.put("knowledge_cutoff", cutoff.toString()));
  }

  /** Puts a time into the past or removes it, which Atlas itself never allows. */
  private void setIngestion(String value) throws Exception {
    sql("alter table source_file disable trigger all");
    sql("alter table source_file alter column received_at drop not null");
    sql("update source_file set received_at = " + value);
  }

  @Test
  void aDailyImportShowsAShortDelay() throws Exception {
    Instant cutoff = Instant.now().minus(3, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
    setCutoff(cutoff);
    Instant before = Instant.now().minusSeconds(5);
    JsonNode t = timing(calculated(dir));
    Instant ingested = Instant.parse(t.get("ingestedAt").asText());
    assertEquals(cutoff, Instant.parse(t.get("declaredCutoff").asText()));
    assertTrue(ingested.isAfter(before) && ingested.isBefore(Instant.now().plusSeconds(5)), t.toString());
    assertEquals(Duration.between(cutoff, ingested), Duration.parse(t.get("ingestionDelay").asText()));
    assertTrue(t.get("ingestionDelayText").asText().matches("[34] minutes.* after the cutoff"), t.toString());
    assertFalse(Instant.parse(t.get("calculatedAt").asText()).isBefore(ingested));
  }

  /** Loading history is legitimate: a long delay changes no state and blocks nothing. */
  @Test
  void aBackfillShowsALongDelayAndIsPublished() throws Exception {
    String run = calculated(dir);
    assertTrue(timing(run).get("ingestionDelayText").asText().matches("[0-9]+ days.* after the cutoff"));
    JsonNode view = analyst.get(runPath(run)).json();
    assertEquals("READY_FOR_REVIEW", view.get("data").asText());
    assertEquals(1, view.get("exceptions").size(), "only the limit breach");
    published(run);
    assertEquals("PUBLISHED", analyst.get(runPath(run)).json().get("review").asText());
  }

  @Test
  void filesThatArriveAtTheCutoffHaveNoDelay() throws Exception {
    String run = calculated(dir);
    setIngestion("'2025-01-04T08:00:00Z'");
    assertEquals("PT0S", timing(run).get("ingestionDelay").asText());
    assertEquals("At the cutoff", timing(run).get("ingestionDelayText").asText());
  }

  @Test
  void aFutureCutoffIsStillRefusedAndStoresNothing() throws Exception {
    long files = count("source_file");
    setCutoff(Instant.now().plus(1, ChronoUnit.HOURS));
    refused(422, "CUTOFF_IN_FUTURE", operations.upload(key(), dir));
    assertEquals(2, atlas("submit", dir.resolve("manifest.json").toString()).exit());
    assertEquals(files, count("source_file"));
    assertEquals(0, count("run"));
  }

  @Test
  void aReplayKeepsTheOriginalReceipt() throws Exception {
    String run = calculated(dir);
    JsonNode first = timing(run);
    assertEquals("MATCHES", atlas("recheck", run).json().get("status").asText());
    assertEquals(run, submit(dir), "the same files find the same run");
    assertEquals(first, timing(run));
    JsonNode history = historyOf(run);
    assertEquals(first.get("ingestedAt"), history.get("ingested_at"));
    assertEquals(first.get("ingestionDelay"), history.get("ingestion_delay"));
    assertEquals(first.get("calculatedAt"), history.get("calculated_at"));
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
  }

  /** A correction arrived later. Bringing the first files back does not make them arrive again. */
  @Test
  void eachRevisionKeepsTheReceiptOfItsOwnFiles() throws Exception {
    String first = calculated(dir);
    JsonNode original = timing(first);
    replace("prices-closing.csv", "243.36", "243.40");
    String second = calculated(dir);
    assertTrue(at(timing(second), "ingestedAt").isAfter(at(original, "ingestedAt")));
    assertEquals(original, timing(first));

    copyAgain();
    String third = calculated(dir);
    assertNotEquals(first, third);
    assertEquals(original.get("ingestedAt"), timing(third).get("ingestedAt"));
    assertTrue(at(timing(third), "calculatedAt").isAfter(at(original, "calculatedAt")));

    JsonNode compared = analyst.get(runPath(second) + "/changes?since=" + first).json();
    assertEquals(original, compared.get("before").get("timing"));
    assertEquals(timing(second), compared.get("after").get("timing"));
    for (JsonNode r : analyst.get(runPath(first) + "/history").json().get("items")) {
      assertEquals(timing(r.get("id").asText()), r.get("timing"));
    }
  }

  @Test
  void aReceiptThatIsNotOnRecordIsLeftOut() throws Exception {
    String run = calculated(dir);
    setIngestion("null");
    JsonNode t = timing(run);
    assertFalse(t.has("ingestedAt") || t.has("ingestionDelay") || t.has("ingestionDelayText"), t.toString());
    assertTrue(t.has("declaredCutoff") && t.has("calculatedAt"));
    assertTrue(historyOf(run).get("ingested_at").isNull());
    JsonNode id = published(run);
    JsonNode report = report(run, id, "json").json().get("timing");
    assertTrue(report.get("recorded_by_atlas").get("ingested_at").isNull());
    assertTrue(report.get("ingestion_delay").isNull());
    String page = new String(report(run, id, "html").body(), StandardCharsets.UTF_8);
    assertTrue(page.contains("<th>Files received by Atlas</th><td>Not available</td>"), page);
  }

  @Test
  void aRunThatWaitsHasNoCalculationTime() throws Exception {
    server.close(); // Its worker would calculate at once.
    server = null;
    String run = submit(dir);
    assertTrue(historyOf(run).get("calculated_at").isNull());
    assertFalse(historyOf(run).get("ingested_at").isNull());
  }

  @Test
  void thePublishedReportSaysTheSameAsTheApiAndCanBeWrittenAgain() throws Exception {
    String run = calculated(dir);
    JsonNode id = published(run);
    JsonNode api = timing(run);
    Reply json = report(run, id, "json");
    JsonNode t = json.json().get("timing");
    assertEquals(api.get("declaredCutoff"), t.get("declared_by_source").get("knowledge_cutoff"));
    assertEquals(api.get("ingestedAt"), t.get("recorded_by_atlas").get("ingested_at"));
    assertEquals(api.get("calculatedAt"), t.get("recorded_by_atlas").get("calculated_at"));
    assertEquals(api.get("ingestionDelay"), t.get("ingestion_delay"));
    assertEquals(api.get("ingestionDelayText"), t.get("ingestion_delay_text"));
    Reply html = report(run, id, "html");
    String page = new String(html.body(), StandardCharsets.UTF_8);
    assertTrue(page.contains(api.get("ingestionDelayText").asText()));
    assertTrue(page.contains("does not show that the data was available by the cutoff"));

    ValidationResult set = Methods.RELEASED.choose(1).validate(
        SourceFile.read(dir.resolve("manifest.json")), InputFiles.in(dir), false);
    PublishedReport again = Database.from(environment).inTransaction(c -> PublishedReport.write(set,
        Methods.RELEASED.choose(1).calculate(set),
        RunStore.run(c, UUID.fromString(bookId), UUID.fromString(run)).orElseThrow(),
        ReviewStore.events(c, UUID.fromString(run)),
        RunStore.result(c, UUID.fromString(run)).orElseThrow().report(),
        SourceStore.strengths(c, UUID.fromString(run))));
    assertArrayEquals(json.body(), again.json().content());
    assertArrayEquals(html.body(), again.html().content());
  }

  private static Instant at(JsonNode timing, String field) {
    return Instant.parse(timing.get(field).asText());
  }

  private JsonNode published(String run) throws Exception {
    String path = runPath(run);
    assertEquals(201, decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), null).status());
    assertEquals(201, decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Seen").status());
    Reply r = reviewer.send(path + "/publications", key(), version(reviewer, path), java.util.Map.of());
    assertEquals(201, r.status());
    return r.json().get("id");
  }

  private Reply report(String run, JsonNode id, String kind) throws Exception {
    return reviewer.get(runPath(run) + "/publications/" + id.asText() + "/report." + kind);
  }
}
