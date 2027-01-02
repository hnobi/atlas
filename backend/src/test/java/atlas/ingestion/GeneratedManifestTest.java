package atlas.ingestion;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.domain.InvalidInputException;
import atlas.ingestion.BatchValidator.Rules;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Version 2 keeps apart what Atlas saw, what the source stated and what somebody decided. */
class GeneratedManifestTest {
  private static final Path EXAMPLE = Path.of("../example");
  private static final Path FRIDAY = EXAMPLE.resolve("batches");
  private static final Instant CLOSE = Instant.parse("2025-01-03T21:00:00Z");
  private static final ObjectMapper JSON = new ObjectMapper();

  private static RunManifest example(Path folder) {
    return BatchValidator.manifest(SourceFile.read(folder.resolve("manifest.json")), false);
  }

  /** The example as Atlas would describe it, with each file changed as asked. */
  private static RunManifest generated(Path folder, UnaryOperator<BatchManifest> change) {
    RunManifest m = example(folder);
    return new RunManifest(2, m.organisation(), m.book(), m.openingSession(), m.closingSession(), m.knowledgeCutoff(),
        m.calendarFile(), m.calendarSha256(), m.policyFile(), m.policySha256(), m.fxPolicies(), m.batches().stream()
            .map(b -> with(b, b.exportedAt(), b.receivedAt(), b.rowCount(),
                BatchValidator.countRows(SourceFile.read(folder.resolve(b.file()))))).map(change).toList());
  }

  private static BatchManifest with(BatchManifest b, Instant exported, Instant received, Integer rows, Integer seen) {
    return new BatchManifest(b.role(), b.organisation(), b.book(), b.session(), b.file(), b.producingSystem(),
        b.exportId(), exported, received, b.sha256(), rows, b.mappingVersion(), b.coverage(), b.completeConfirmedBy(),
        "Export of " + b.file(), seen, null);
  }

  private static BatchManifest silent(BatchManifest b, String confirmedBy) {
    return new BatchManifest(b.role(), b.organisation(), b.book(), b.session(), b.file(), b.producingSystem(), null,
        null, b.receivedAt(), b.sha256(), null, b.mappingVersion(), null, confirmedBy, b.originalName(),
        b.rowsObserved(), b.original());
  }

  private static ValidationResult judge(RunManifest set, Rules rules) {
    return BatchValidator.validate(set.write(), InputFiles.in(FRIDAY), true, rules);
  }

  private static List<String> problems(UnaryOperator<BatchManifest> change, Rules rules) {
    return judge(generated(FRIDAY, change), rules).problems().stream().map(p -> p.code() + " " + p.file()).toList();
  }

  private static UnaryOperator<BatchManifest> only(Role role, UnaryOperator<BatchManifest> change) {
    return b -> b.role() == role ? change.apply(b) : b;
  }

  @ParameterizedTest
  @ValueSource(strings = {"batches", "batches-valuation-break"})
  void itReadsAsItWasWritten(String folder) {
    for (UnaryOperator<BatchManifest> change : List.<UnaryOperator<BatchManifest>>of(
        b -> b, b -> silent(b, "olga"), b -> silent(b, null))) {
      RunManifest set = generated(EXAMPLE.resolve(folder), change);
      assertEquals(set, RunManifest.read(set.write().content()));
      assertArrayEquals(set.write().content(), set.write().content());
    }
  }

  /** Method 3 needs FX policies, which older methods do not know. */
  @Test
  void itKeepsTheFxPoliciesOfBothCloses() {
    SourceFile policy = SourceFile.read(EXAMPLE.resolve("fx-policy.json"));
    RunManifest.Pin opening = new RunManifest.Pin("opening.json", policy.sha256());
    RunManifest.Pin closing = new RunManifest.Pin("closing.json", policy.sha256());
    SourceFile trial = RunManifest.with(generated(FRIDAY, b -> b).write(), new RunManifest.FxPolicyFiles(opening, closing),
        Instant.parse("2025-01-05T00:00:00Z"));
    RunManifest set = RunManifest.read(trial.content());
    assertEquals(new RunManifest.FxPolicyFiles(opening, closing), set.fxPolicies());
    assertEquals(Instant.parse("2025-01-05T00:00:00Z"), set.knowledgeCutoff());
    assertEquals(set, RunManifest.read(set.write().content()));
    InputFiles files = name -> name.equals("opening.json") || name.equals("closing.json") ? policy
        : InputFiles.in(FRIDAY).open(name);
    assertEquals(List.of(), BatchValidator.validate(set.write(), files, true, Rules.THREE).problems());
  }

  @Test
  void whatTheSourceDoesNotSayIsNotThere() throws Exception {
    JsonNode batch = JSON.readTree(generated(FRIDAY, b -> silent(b, "olga")).write().content()).get("batches").get(0);
    assertEquals(JSON.createObjectNode(), batch.get("declared"));
    assertEquals(1, batch.get("observed").get("row_count").asInt());
    assertEquals("olga", batch.get("decided").get("complete_confirmed_by").asText());
  }

  @Test
  void bothVersionsOfTheExampleAreJudgedTheSame() {
    for (Rules rules : List.of(Rules.ONE, Rules.TWO)) {
      ValidationResult one = BatchValidator.validate(
          SourceFile.read(FRIDAY.resolve("manifest.json")), InputFiles.in(FRIDAY), true, rules);
      ValidationResult two = judge(generated(FRIDAY, b -> b), rules);
      assertTrue(one.accepted() && two.accepted());
      assertEquals(one.batches().stream().map(BatchResult::rows).toList(),
          two.batches().stream().map(BatchResult::rows).toList());
      assertEquals(one.excluded(), two.excluded());
    }
  }

  @Test
  void aSourceMayStateNothingIfAPersonAnswersForTheFile() {
    for (Rules rules : List.of(Rules.ONE, Rules.TWO)) {
      assertEquals(List.of(), problems(b -> silent(b, "olga"), rules));
    }
    assertEquals(List.of("INCOMPLETE_COVERAGE activity.csv"),
        problems(only(Role.ACTIVITY, b -> silent(b, null)), Rules.TWO));
  }

  @Test
  void aStatedCountIsComparedAndAnAbsentOneIsNot() {
    for (int wrong : new int[] {0, 1, 3}) {
      assertEquals(List.of("ROW_COUNT_MISMATCH activity.csv"), problems(
          only(Role.ACTIVITY, b -> with(b, b.exportedAt(), b.receivedAt(), wrong, 2)), Rules.TWO), "stated " + wrong);
    }
    assertEquals(List.of(), problems(
        only(Role.ACTIVITY, b -> with(b, b.exportedAt(), b.receivedAt(), null, 2)), Rules.TWO));
    for (int wrong : new int[] {0, 1, 3}) {
      assertTrue(problems(only(Role.ACTIVITY, b -> with(b, b.exportedAt(), b.receivedAt(), null, wrong)), Rules.TWO)
          .contains("ROW_COUNT_MISMATCH activity.csv"), "counted " + wrong);
    }
  }

  /** Without an export time the arrival is the latest it can have been, so what is surely too early is still found. */
  @Test
  void aFileThatArrivedBeforeTheCloseWasExportedBeforeIt() {
    Instant early = CLOSE.minusSeconds(1);
    assertEquals(List.of("EXPORTED_TOO_EARLY control-cash.csv"),
        problems(only(Role.CONTROL_CASH, b -> with(b, null, early, 1, 1)), Rules.TWO));
    assertEquals(List.of(), problems(only(Role.CONTROL_CASH, b -> with(b, null, early, 1, 1)), Rules.ONE));
    assertEquals(List.of(), problems(only(Role.CONTROL_CASH, b -> with(b, null, CLOSE, 1, 1)), Rules.TWO));
    assertEquals("Received at " + early + ", before the session of 2025-01-03 closed at " + CLOSE
        + ". Export it again after the close", judge(generated(FRIDAY, only(Role.CONTROL_CASH,
            b -> with(b, null, early, 1, 1))), Rules.TWO).problems().getFirst().message());
  }

  @Test
  void anEventAfterTheArrivalIsRefusedToo() {
    List<String> found = problems(only(Role.ACTIVITY,
        b -> with(b, null, Instant.parse("2025-01-03T15:10:00Z"), 2, 2)), Rules.ONE);
    assertTrue(found.contains("FUTURE_EVENT activity.csv"), found.toString());
  }

  @Test
  void aPriceThatBecameAvailableAfterTheArrivalIsRefused() {
    List<String> found = problems(b -> b.role() == Role.PRICES && b.session().toString().equals("2025-01-03")
        ? with(b, null, CLOSE, 1, 1) : b, Rules.TWO);
    assertEquals(List.of("EXPORTED_TOO_EARLY prices-closing.csv"), found);
  }

  @Test
  void onlyAtlasWritesIt() {
    BatchValidator.requireFromOutside(SourceFile.read(FRIDAY.resolve("manifest.json")));
    SourceFile own = generated(FRIDAY, b -> b).write();
    assertThrows(InvalidInputException.class, () -> BatchValidator.requireFromOutside(own));
    assertThrows(InvalidInputException.class, () -> example(FRIDAY).write());
  }

  private static void refused(String message, Consumer<ObjectNode> change) throws Exception {
    ObjectNode root = (ObjectNode) JSON.readTree(generated(FRIDAY, b -> b).write().content());
    change.accept(root);
    InvalidInputException e = assertThrows(InvalidInputException.class,
        () -> RunManifest.read(JSON.writeValueAsBytes(root)));
    assertTrue(e.getMessage().contains(message), e.getMessage());
  }

  @Test
  void thePartsAreNotMixed() throws Exception {
    refused("manifest_version", r -> r.put("manifest_version", 3));
    refused("manifest_version", r -> r.put("manifest_version", "2"));
    refused("manifest_version", r -> r.putNull("manifest_version"));
    refused("unexpected field", r -> r.remove("manifest_version"));
    refused("declared has unexpected field sha256", r -> part(r, "declared").put("sha256", "x"));
    refused("observed has unexpected field coverage", r -> part(r, "observed").put("coverage", "COMPLETE"));
    refused("decided has unexpected field exported_at", r -> part(r, "decided").put("exported_at", "x"));
    refused("export_id must be a string", r -> part(r, "declared").putNull("export_id"));
    refused("row_count must be a whole number", r -> part(r, "declared").put("row_count", -1));
    refused("received_at must be a string", r -> part(r, "observed").remove("received_at"));
  }

  private static ObjectNode part(ObjectNode root, String name) {
    return (ObjectNode) root.get("batches").get(0).get(name);
  }

  @Test
  void rowsAreCountedOnlyInReadableFiles() {
    assertEquals(2, count("a,b\n1,2\n\"3\n3\",4\n"));
    assertEquals(0, count("a,b\n"));
    assertEquals(0, count(""));
    assertNull(count("a,b\n\"1,2\n"));
    assertNull(BatchValidator.countRows(SourceFile.of(new byte[] {(byte) 0xff})));
    assertFalse(example(FRIDAY).isGenerated());
  }

  private static Integer count(String text) {
    return BatchValidator.countRows(SourceFile.of(text.getBytes(StandardCharsets.UTF_8)));
  }
}
