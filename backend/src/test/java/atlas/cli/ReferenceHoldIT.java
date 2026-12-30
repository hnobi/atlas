package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A run whose policy or calendar has been replaced since is held, and so is everything that follows from it. */
class ReferenceHoldIT extends ApiTestBase {
  private static final String REPLACED = "RULES_REPLACED";

  @TempDir Path made;

  /** Puts a stricter policy into the set of 3 January, recorded and effective as given, and registers it. */
  private void stricter(String version, String effective, String recorded) throws IOException {
    editPolicy(p -> p.put("version", version).put("max_weight", "0.70").put("effective_from", effective)
        .put("recorded_at", recorded));
    register("policy", dir.resolve("policy.json"));
  }

  private void register(String kind, Path file) throws IOException {
    assertEquals(0, atlas("register-" + kind, ORGANISATION, BOOK, file.toString()).exit());
  }

  private boolean replaced(String run) throws Exception {
    boolean held = analyst.get(runPath(run)).json().get("rulesReplaced").asBoolean();
    assertEquals(held, historyOf(run).get("rules_replaced").asBoolean());
    assertEquals(held, reasons(analyst, runPath(run), "SUBMIT").contains(REPLACED));
    return held;
  }

  @Test
  void anApprovedRunIsNotPublishedOnceItsPolicyIsReplaced() throws Exception {
    grant("rita", "REVIEWER");
    Session rita = new Session("rita");
    String run = calculated(dir);
    String path = runPath(run);
    assertFalse(replaced(run));
    assertEquals(201, decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), null).status());
    assertEquals(201, decide(rita, path, version(rita, path), "APPROVE", List.of("x1"), "Fine").status());
    String seen = version(rita, path);

    stricter("2", "2025-01-01", "2025-01-04T07:00:00Z");
    refused(412, "REVIEW_CHANGED", rita.send(path + "/publications", key(), seen, Map.of()));
    refused(409, REPLACED, rita.send(path + "/publications", key(), version(rita, path), Map.of()));
    assertEquals(0, count("publication"));
    JsonNode first = analyst.get("/v1/books").json().get("items").get(0);
    assertEquals(1, first.get("status").get("attention").asInt(), "someone has to import it again");
    assertTrue(analyst.get("/v1/books/" + bookId + "/runs").json().get("items").get(0).get("rulesReplaced")
        .asBoolean());

    // The way out: the same files with the policy in force, reviewed again.
    String again = calculated(dir);
    assertFalse(replaced(again));
    assertEquals("0.70", analyst.get(runPath(again) + "/report").json().get("max_weight").asText());
    assertEquals(201, decide(analyst, runPath(again), version(analyst, runPath(again)), "SUBMIT", List.of(), null)
        .status());
  }

  @Test
  void aSubmittedRunCanStillBeRejected() throws Exception {
    grant("rita", "REVIEWER");
    Session rita = new Session("rita");
    String path = runPath(calculated(dir));
    assertEquals(201, decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), null).status());
    stricter("2", "2025-01-01", "2025-01-04T07:00:00Z");
    refused(409, REPLACED, decide(rita, path, version(rita, path), "APPROVE", List.of("x1"), "Fine"));
    assertEquals(201, decide(rita, path, version(rita, path), "REJECT", List.of(), "Old policy").status());
  }

  /** The later session uses the right policy itself, but opens from a close that was checked under the old one. */
  @Test
  void laterSessionsWaitForTheOneThatWasReplaced() throws Exception {
    String first = calculated(dir);
    stricter("2", "2025-01-01", "2025-01-04T07:00:00Z");
    Files.copy(dir.resolve("policy.json"), made.resolve("policy.json"));
    ObjectNode manifest = (ObjectNode) JSON.readTree(nextDay.resolve("manifest.json").toFile());
    byte[] policy = Files.readAllBytes(made.resolve("policy.json"));
    ((ObjectNode) manifest.get("policy")).put("sha256", sha256(policy));
    Files.write(nextDay.resolve("policy.json"), policy);
    JSON.writeValue(nextDay.resolve("manifest.json").toFile(), manifest);

    String second = calculated(nextDay);
    assertTrue(replaced(first));
    assertFalse(replaced(second));
    assertEquals(List.of("OPENING_SUPERSEDED"), reasons(analyst, runPath(second), "SUBMIT"));
    calculated(dir);
    assertEquals(List.of("OPENING_SUPERSEDED"), reasons(analyst, runPath(second), "SUBMIT"));
    assertEquals(List.of(), reasons(analyst, runPath(calculated(nextDay)), "SUBMIT"));
  }

  /** Only a rule that applied at the time counts, so an ordinary change of policy leaves the past alone. */
  @Test
  void aPolicyForLaterSessionsHoldsNothing() throws Exception {
    String run = calculated(dir);
    stricter("2", "2025-01-06", "2025-01-04T07:00:00Z");
    assertFalse(replaced(run));
    stricter("3", "2025-01-01", "2025-01-04T08:00:01Z");
    assertFalse(replaced(run));
  }

  @Test
  void aCorrectedCalendarHoldsOnlyTheSessionsItChanges() throws Exception {
    String first = calculated(dir);
    String second = calculated(nextDay);
    String text = Files.readString(dir.resolve("calendar.json")).replaceAll("\\s", "");
    for (String[] c : List.of(new String[] {"example-2", "13:00"}, new String[] {"example-3", "16:00"})) {
      Path file = made.resolve(c[0]);
      Files.writeString(file, text.replace("example-1", c[0])
          .replace("\"2025-01-06\",\"close\":\"16:00\"", "\"2025-01-06\",\"close\":\"" + c[1] + "\""));
      register("calendar", file);
      assertFalse(replaced(first));
      assertEquals(c[1].equals("13:00"), replaced(second), "a version that agrees again releases it");
    }
  }

  /** As after an upgrade: nobody has vouched for the rules of the stored runs yet. */
  @Test
  void aBookWithNothingRegisteredIsHeld() throws Exception {
    String run = calculated(dir);
    sql("alter table book_reference disable trigger user; delete from book_reference");
    assertTrue(replaced(run));
    for (String kind : List.of("policy", "calendar")) {
      assertTrue(replaced(run));
      register(kind, dir.resolve(kind + ".json"));
    }
    assertFalse(replaced(run));
  }
}
