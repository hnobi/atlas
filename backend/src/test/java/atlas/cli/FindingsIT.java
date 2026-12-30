package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.BookStore;
import atlas.adapters.Database;
import atlas.adapters.ReferenceStore;
import atlas.adapters.ReferenceStore.Reference;
import atlas.adapters.RunStore;
import atlas.adapters.RunStore.BookKey;
import atlas.application.ScheduleService;
import atlas.ingestion.SourceFile;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The defects found by the reviews since a307b5b. Each let something unverified look clean, or locked people out. */
class FindingsIT extends ApiTestBase {
  private Path withCalendar(Path set, String name, String from, String to) throws IOException {
    Path target = changed(set, name);
    String text = Files.readString(target.resolve("calendar.json")).replaceAll("\\s", "").replace(from, to);
    assertTrue(text.contains(to), from);
    Files.writeString(target.resolve("calendar.json"), text);
    pin(target, (ObjectNode) JSON.readTree(target.resolve("manifest.json").toFile()));
    return target;
  }

  private int register(String kind, Path file) throws IOException {
    return atlas("register-" + kind, ORGANISATION, BOOK, file.toString()).exit();
  }

  @Test
  void aSessionAfterAGapIsNotCalculated() throws Exception {
    calculated(dir);
    Path third = thirdDay();
    Outcome r = atlas("submit", third.resolve("manifest.json").toString());
    assertEquals(2, r.exit(), r.text());
    assertTrue(r.text().contains("2025-01-06"), r.text());
    ObjectNode wanted = imported(third);
    refused(409, "PREVIOUS_SESSION_MISSING", analyst.submit(key(), wanted));
    assertEquals(1, count("run"));

    calculated(nextDay);
    assertEquals(202, analyst.submit(key(), wanted.put("bookRevision", bookRevision())).status());
  }

  @Test
  void anEarlierSessionMustReachTheFirstOne() throws Exception {
    calculated(thirdDay());
    refused(409, "PREVIOUS_SESSION_MISSING", analyst.submit(key(), imported(dir)));
    String second = calculated(nextDay);
    calculated(dir);
    assertTrue(historyOf(second).get("opening_superseded").asBoolean());
  }

  /** A book from before the check may hold such a run already. */
  @Test
  void aStoredRunAfterAGapIsHeld() throws Exception {
    String third = calculated(thirdDay());
    sql("insert into run (organisation_id, id, book_id, opening_session, closing_session, revision, input_digest, "
        + "canonical_input, manifest_sha256, knowledge_cutoff, build_version, submitted_by) select organisation_id, "
        + "gen_random_uuid(), book_id, '2025-01-02', '2025-01-03', 1, 'x', canonical_input, manifest_sha256, knowledge_cutoff, "
        + "build_version, submitted_by from run");
    sql("insert into job (organisation_id, run_id) select organisation_id, id from run where input_digest = 'x'");
    assertTrue(historyOf(third).get("opening_superseded").asBoolean());
  }

  @Test
  void aCorrectionHoldsEveryLaterSession() throws Exception {
    calculated(dir);
    String second = calculated(nextDay);
    String third = calculated(thirdDay());
    assertFalse(reasons(analyst, runPath(third), "SUBMIT").contains("OPENING_SUPERSEDED"));

    replace("prices-closing.csv", "243.36", "243.40");
    calculated(dir);
    for (String run : List.of(second, third)) {
      assertTrue(reasons(analyst, runPath(run), "SUBMIT").contains("OPENING_SUPERSEDED"));
      assertTrue(historyOf(run).get("opening_superseded").asBoolean());
    }
    String again = calculated(nextDay);
    assertFalse(historyOf(again).get("opening_superseded").asBoolean());
    assertTrue(historyOf(third).get("opening_superseded").asBoolean(), "it opened from the run that was replaced");
  }

  @Test
  void anImportCannotLoosenThePolicy() throws Exception {
    Path full = EXAMPLES.resolve("batches-valuation-break");
    refused(422, "POLICY_NOT_REGISTERED", operations.upload(key(), full));
    assertEquals(0, register("policy", full.resolve("policy.json")));
    String blocked = calculated(full);
    assertEquals("BLOCKED", historyOf(blocked).get("data_state").asText());

    // The older policy is registered too, but it no longer applies.
    refused(422, "POLICY_NOT_CURRENT", operations.upload(key(), dir));
    refused(422, "POLICY_NOT_CURRENT", operations.preview(dir));
    assertEquals(2, atlas("submit", dir.resolve("manifest.json").toString()).exit());
    editPolicy(p -> p.put("max_weight", "0.80"));
    assertEquals(2, register("policy", dir.resolve("policy.json")), "a version never changes");
    refused(422, "POLICY_NOT_REGISTERED", operations.upload(key(), dir));
    assertEquals(1, count("run"));

    // An administrator may decide it, as a new version. A set for an earlier cutoff keeps the policy of its time.
    editPolicy(p -> p.put("version", "2").put("recorded_at", "2025-01-04T08:30:00Z"));
    assertEquals(0, register("policy", dir.resolve("policy.json")));
    refused(422, "INVALID_MANIFEST", operations.upload(key(), dir)); // Recorded after the cutoff.
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T09:00:00Z"));
    assertEquals(201, operations.upload(key(), dir).status());
    assertEquals(2, register("policy", EXAMPLES.resolve("batches/calendar.json")));
  }

  @Test
  void anImportCannotChangeTheCalendar() throws Exception {
    calculated(dir);
    calculated(nextDay);
    calculated(thirdDay());
    // 6 January becomes a closure, so 3 and 7 January look consecutive.
    String[] closed = {"{\"date\":\"2025-01-06\",\"close\":\"16:00\"},", ""};
    Path skipping = changed(nextDay, "skipping", "2025-01-07", "2025-01-08", "2025-01-06", "2025-01-07");
    Path same = withCalendar(skipping, "same", closed[0], closed[1]);
    Files.writeString(same.resolve("calendar.json"), Files.readString(same.resolve("calendar.json"))
        .replace("\"closures\":[", "\"closures\":[\"2025-01-06\","));
    pin(same, (ObjectNode) JSON.readTree(same.resolve("manifest.json").toFile()));
    refused(422, "CALENDAR_NOT_REGISTERED", operations.upload(key(), same));
    assertEquals(2, register("calendar", same.resolve("calendar.json")), "a version never changes");

    // If an administrator corrects the calendar, there is still one current run for each closing session.
    Path corrected = withCalendar(same, "corrected", "\"example-1\"", "\"example-2\"");
    assertEquals(0, register("calendar", corrected.resolve("calendar.json")));
    calculated(corrected);
    JsonNode runs = analyst.get("/v1/books/" + bookId + "/runs?current=true&from=2025-01-07").json().get("items");
    assertEquals(1, runs.size());
    assertEquals(2, runs.get(0).get("revision").asInt());
    refused(422, "CALENDAR_OUTDATED", operations.upload(key(), changed(nextDay, "old", "240.00", "240.01")));
    // The old version still serves for the sessions on which both agree.
    assertEquals(201, operations.upload(key(), changed(dir, "agrees", "243.36", "243.40")).status());

    Path shorter = withCalendar(corrected, "shorter", "\"example-2\"", "\"example-3\"");
    withoutFirstSession(shorter.resolve("calendar.json"));
    assertEquals(2, register("calendar", shorter.resolve("calendar.json")), "it must still cover the earlier sessions");
  }

  private static void withoutFirstSession(Path calendar) throws IOException {
    Files.writeString(calendar, Files.readString(calendar)
        .replace("{\"date\":\"2024-12-31\",\"close\":\"16:00\"},", "").replace("\"2025-01-01\",", ""));
  }

  @Test
  void noAcceptedDateCanBreakTheDatabase() throws Exception {
    for (String cutoff : List.of("2025-01-05T00:00:00+14:01", "2025-01-05T00:00:00+16:00", "2025-01-05T00:00:00+18:00",
        "2025-01-05T00:00:00-16:00")) {
      editManifest(m -> m.put("knowledge_cutoff", cutoff));
      refused(422, "INVALID_MANIFEST", operations.upload(key(), dir));
    }
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-05T00:00:00+14:00").put("opening_session", "0000-01-02"));
    refused(422, "INVALID_MANIFEST", operations.upload(key(), dir));
    editManifest(m -> m.put("opening_session", "2025-01-02"));
    assertEquals(201, operations.upload(key(), dir).status());
    assertEquals(200, analyst.get("/v1/books").status());
    assertEquals(200, analyst.get("/v1/books/" + bookId + "/waiting").status());
  }

  /** Otherwise nothing could ever be newer. */
  @Test
  void aCutoffInTheFutureIsRefused() throws Exception {
    editManifest(m -> m.put("knowledge_cutoff", "2099-01-01T00:00:00Z"));
    refused(422, "CUTOFF_IN_FUTURE", operations.upload(key(), dir));
  }

  @Test
  void aVeryPreciseCutoffCanBeCalculatedAsShown() throws Exception {
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T08:00:00.1234567Z"));
    ObjectNode wanted = imported(dir);
    String shown = analyst.get("/v1/books/" + bookId + "/waiting").json().get("imports").get(0)
        .get("knowledgeCutoff").asText();
    refused(422, "MANIFEST_MISMATCH", analyst.submit(key(), wanted.deepCopy().put("knowledgeCutoff",
        "2025-01-04T08:00:00.123Z")));
    assertEquals(202, analyst.submit(key(), wanted.put("knowledgeCutoff", shown)).status());
  }

  @Test
  void anImportedCorrectionHoldsLaterSessionsBeforeItIsCalculated() throws Exception {
    calculated(dir);
    String second = calculated(nextDay);
    assertEquals(List.of(), reasons(analyst, runPath(second), "SUBMIT"));
    replace("prices-closing.csv", "243.36", "243.40");
    ObjectNode first = imported(dir);
    assertEquals(List.of("CORRECTION_WAITING"), reasons(analyst, runPath(second), "SUBMIT"));
    replace("prices-closing.csv", "243.40", "243.41");
    imported(dir);
    finished(accepted(analyst.submit(key(), first)));
    String path = runPath(calculated(nextDay));
    assertTrue(reasons(analyst, path, "SUBMIT").contains("CORRECTION_WAITING"), "a newer one is waiting");
    calculated(dir);
    assertFalse(reasons(analyst, runPath(calculated(nextDay)), "SUBMIT").contains("CORRECTION_WAITING"));
  }

  /** Files that know less than the current run are not a correction of it, and may never be calculated. */
  @Test
  void anOlderImportDoesNotHoldTheCurrentRun() throws Exception {
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T12:00:00Z"));
    String run = calculated(dir);
    copyAgain();
    imported(dir);
    assertEquals(List.of(), reasons(analyst, runPath(run), "SUBMIT"));
  }

  @Test
  void nobodyWhoEverSubmittedARunCanApproveIt() throws Exception {
    String run = submit(dir);
    atlas("work");
    grant("ana", "REVIEWER");
    grant("rita", "REVIEWER");
    grant("bob", "ANALYST");
    Session rita = new Session("rita");
    Session bob = new Session("bob");
    String path = runPath(run);
    assertEquals(201, decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), null).status());
    assertEquals(201, decide(rita, path, version(rita, path), "REJECT", List.of(), "Not yet").status());
    assertEquals(201, decide(bob, path, version(bob, path), "SUBMIT", List.of(), "Again").status());
    refused(403, "SECOND_PERSON_REQUIRED",
        decide(analyst, path, version(analyst, path), "APPROVE", List.of("x1"), "Fine"));
    assertEquals(201, decide(rita, path, version(rita, path), "APPROVE", List.of("x1"), "Fine").status());
  }

  // The review of 4330cbf..89d488d.

  /** Policy 2, recorded at 08:30, needs an external valuation, and it is 5 pounds away. */
  private void blockedUnderPolicyTwo() throws Exception {
    supplyValuation("2025-01-03,28480.16,805.84,-16.91,p1,ext-1");
    editPolicy(p -> p.put("version", "2").put("recorded_at", "2025-01-04T08:30:00Z"));
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T09:00:00Z"));
    assertEquals(0, register("policy", dir.resolve("policy.json")));
  }

  @Test
  void anEarlierCutoffCannotBringBackTheOldPolicy() throws Exception {
    ObjectNode early = imported(dir);
    blockedUnderPolicyTwo();
    String blocked = calculated(dir);
    assertEquals("BLOCKED", historyOf(blocked).get("data_state").asText());
    refused(422, "CUTOFF_TOO_EARLY", analyst.submit(key(), early.put("bookRevision", bookRevision())));
    copyAgain();
    replace("prices-closing.csv", "243.36", "243.40");
    refused(422, "CUTOFF_TOO_EARLY", operations.upload(key(), dir));
    assertEquals(1, count("run"));
  }

  /** The other order: the set that knows more has been imported but not calculated. */
  @Test
  void aSetThatKnowsMoreHoldsTheRunWhicheverCameFirst() throws Exception {
    blockedUnderPolicyTwo();
    imported(dir);
    copyAgain();
    String early = calculated(dir);
    assertEquals(List.of("CORRECTION_WAITING"), reasons(analyst, runPath(early), "SUBMIT"));
  }

  @Test
  void aReviewerIsToldOfAPolicyRecordedAfterTheCutoff() throws Exception {
    String path = runPath(calculated(dir));
    assertFalse(analyst.get(path + "/reviews").json().has("laterPolicy"));
    String seen = version(analyst, path);
    blockedUnderPolicyTwo();
    assertEquals("training-mandate version 2, recorded 2025-01-04T08:30:00Z",
        analyst.get(path + "/reviews").json().path("laterPolicy").asText());
    refused(412, "REVIEW_CHANGED", decide(analyst, path, seen, "SUBMIT", List.of(), null));
    assertEquals(201, decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), null).status());
  }

  @Test
  void aCommandLineRunDoesNotHideACorrection() throws Exception {
    Path original = changed(dir, "original");
    imported(original);
    replace("prices-closing.csv", "243.36", "243.40");
    imported(dir);
    String run = submit(original);
    atlas("work");
    assertEquals(List.of("CORRECTION_WAITING"), reasons(analyst, runPath(run), "SUBMIT"));
  }

  @Test
  void aSessionRemovedFromTheCalendarNeedsNobody() throws Exception {
    calculated(dir);
    replaceInNextDay("control-cash.csv", "10988.00", "10987.00");
    String gone = calculated(nextDay);
    assertEquals("BLOCKED", historyOf(gone).get("data_state").asText());
    String third = calculated(thirdDay());
    assertEquals(0, register("calendar", withoutMonday()));

    assertTrue(historyOf(gone).path("session_removed").asBoolean());
    assertFalse(historyOf(gone).get("rules_replaced").asBoolean());
    assertTrue(reasons(analyst, runPath(gone), "SUBMIT").contains("SESSION_REMOVED"));
    assertTrue(historyOf(third).get("rules_replaced").asBoolean(), "it opened from that session");
    JsonNode status = analyst.get("/v1/books").json().get("items").get(0).get("status");
    assertEquals(1, status.get("attention").asInt(), "only the one that opened from it");
    assertEquals("2025-01-03", status.get("lastReadySession").asText());
  }

  // The review of 4330cbf..5f29999.

  private JsonNode status() throws Exception {
    return analyst.get("/v1/books").json().get("items").get(0).get("status");
  }

  @Test
  void aWaitingImportOfARemovedSessionHoldsNothing() throws Exception {
    calculated(dir);
    ObjectNode monday = imported(nextDay);
    assertEquals(0, register("calendar", withoutMonday()));
    String tuesday = calculated(fridayToTuesday());

    assertEquals(List.of(), reasons(analyst, runPath(tuesday), "SUBMIT"));
    refused(422, "CALENDAR_OUTDATED", analyst.submit(key(), monday.put("bookRevision", bookRevision())));
    assertEquals(0, status().get("waitingImports").asInt());
    JsonNode listed = analyst.get("/v1/books/" + bookId + "/waiting").json().get("imports");
    assertEquals(1, listed.size(), "it stays visible");
    assertTrue(listed.get(0).path("sessionRemoved").asBoolean());
    assertEquals("2025-01-07", status().get("lastReadySession").asText());
  }

  @Test
  void aRemovedSessionIsNotMissing() throws Exception {
    calculated(dir);
    imported(thirdDay());
    assertEquals(1, status().get("missingSessions").asInt());
    assertEquals(0, register("calendar", withoutMonday()));
    assertEquals(0, status().get("missingSessions").asInt());
    assertEquals(0, analyst.get("/v1/books/" + bookId + "/waiting").json().get("missingSessions").size());
  }

  @Test
  void aPublishedReportOfARemovedSessionSaysSo() throws Exception {
    publish(calculated(dir));
    String monday = calculated(nextDay);
    String path = runPath(monday);
    publish(monday);
    String list = "/v1/books/" + bookId + "/publications";
    JsonNode before = analyst.get(list).json().get("items");
    assertFalse(before.get(0).path("sessionRemoved").asBoolean());
    assertEquals(0, register("calendar", withoutMonday()));

    JsonNode after = analyst.get(list).json().get("items");
    assertTrue(after.get(0).path("sessionRemoved").asBoolean());
    assertFalse(after.get(1).path("sessionRemoved").asBoolean());
    assertEquals(before.get(0).get("jsonSha256"), after.get(0).get("jsonSha256"));
    assertTrue(analyst.get(path + "/reviews").json().get("publication").path("sessionRemoved").asBoolean());
  }

  @Test
  void aHeldRunIsNotTheLastReadySession() throws Exception {
    calculated(dir);
    calculated(nextDay);
    assertEquals("2025-01-06", status().get("lastReadySession").asText());
    replaceInNextDay("prices-closing.csv", "240.00", "240.01");
    imported(nextDay);
    assertEquals("2025-01-03", status().get("lastReadySession").asText(), "a correction is waiting");
    editPolicy(p -> p.put("version", "2").put("recorded_at", "2025-01-04T07:00:00Z"));
    assertEquals(0, register("policy", dir.resolve("policy.json")));
    assertFalse(status().hasNonNull("lastReadySession"), "one is held and the other opened from it");
  }

  // The review of 4330cbf..a690a02.

  /** What a portfolio manager sees, newest first. */
  private JsonNode publishedList() throws Exception {
    grant("mo", "PORTFOLIO_MANAGER");
    return new Session("mo").get("/v1/books/" + bookId + "/publications").json().get("items");
  }

  @Test
  void aPublishedReportSaysWhenItsOpeningWasCorrected() throws Exception {
    publish(calculated(dir));
    publish(calculated(nextDay));
    String digest = publishedList().get(0).get("jsonSha256").asText();
    assertFalse(publishedList().get(0).path("openingSuperseded").asBoolean());
    replace("prices-closing.csv", "243.36", "243.40");
    String corrected = calculated(dir);

    JsonNode monday = publishedList().get(0);
    assertEquals("2025-01-06", monday.get("closingDate").asText());
    assertTrue(monday.path("openingSuperseded").asBoolean());
    assertEquals(digest, monday.get("jsonSha256").asText());
    publish(corrected);
    assertFalse(publishedList().get(0).path("openingSuperseded").asBoolean(), "the correction itself is current");

    replaceInNextDay("prices-opening.csv", "243.36", "243.40");
    String again = calculated(nextDay);
    assertTrue(publishedList().get(1).get("superseded").asBoolean());
    publish(again);
    assertFalse(publishedList().get(0).path("openingSuperseded").asBoolean());
  }

  @Test
  void aPublishedReportSaysWhenItsPolicyWasReplaced() throws Exception {
    String run = calculated(dir);
    publish(run);
    assertFalse(publishedList().get(0).path("rulesReplaced").asBoolean());
    editPolicy(p -> p.put("version", "2").put("recorded_at", "2025-01-04T07:00:00Z"));
    assertEquals(0, register("policy", dir.resolve("policy.json")));
    assertTrue(publishedList().get(0).path("rulesReplaced").asBoolean());
    assertTrue(analyst.get(runPath(run) + "/reviews").json().get("publication").path("rulesReplaced").asBoolean());
  }

  @Test
  void aCorrectionThatOpensOnAnotherDateIsLinked() throws Exception {
    String old = calculated(thirdDay());
    publish(old);
    assertEquals(0, register("calendar", withoutMonday()));
    String run = calculated(fridayToTuesday());
    String replacement = publish(run);

    assertEquals(replacement, publishedList().get(1).path("replacementId").asText());
    for (String either : List.of(old, run)) {
      assertEquals(2, analyst.get(runPath(either) + "/history").json().get("items").size());
    }
    Reply changes = analyst.get(runPath(run) + "/changes?since=" + old);
    assertEquals(200, changes.status());
    assertEquals("2025-01-06", changes.json().get("before").get("openingDate").asText());
    assertEquals("2025-01-03", changes.json().get("after").get("openingDate").asText());
  }

  // The review of 4330cbf..43b2b62.

  private Session reviewer() throws Exception {
    grant("rita", "REVIEWER");
    return new Session("rita");
  }

  private void submitted(String run, String comment) throws Exception {
    String path = runPath(run);
    assertEquals(201, decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), comment).status());
  }

  private void rejected(Session rita, String run) throws Exception {
    submitted(run, null);
    String path = runPath(run);
    assertEquals(201, decide(rita, path, version(rita, path), "REJECT", List.of(), "The price is wrong").status());
  }

  @Test
  void aRejectedSessionHoldsEveryLaterOneUntilItIsApproved() throws Exception {
    String friday = calculated(dir);
    List<String> later = List.of(calculated(nextDay), calculated(tuesday()));
    assertEquals("2025-01-07", status().get("lastReadySession").asText());
    Session rita = reviewer();
    rejected(rita, friday);
    for (String run : later) {
      assertEquals(List.of("OPENING_REJECTED"), reasons(analyst, runPath(run), "SUBMIT"));
      assertTrue(historyOf(run).path("opening_rejected").asBoolean());
      assertTrue(analyst.get(runPath(run)).json().path("openingRejected").asBoolean());
    }
    assertFalse(historyOf(friday).path("opening_rejected").asBoolean());
    assertFalse(status().hasNonNull("lastReadySession"));
    assertEquals(1, status().get("attention").asInt(), "only the rejected one needs someone");

    submitted(friday, "Checked with the source");
    assertEquals(List.of("OPENING_REJECTED"), reasons(analyst, runPath(later.getFirst()), "SUBMIT"));
    String path = runPath(friday);
    assertEquals(201, decide(rita, path, version(rita, path), "APPROVE", List.of("x1"), "Agreed").status());
    for (String run : later) {
      assertEquals(List.of(), reasons(analyst, runPath(run), "SUBMIT"));
    }
    assertEquals("2025-01-07", status().get("lastReadySession").asText());
  }

  @Test
  void anApprovedRunIsNotPublishedOnceItsOpeningIsRejected() throws Exception {
    String friday = calculated(dir);
    String monday = runPath(calculated(nextDay));
    Session rita = reviewer();
    submitted(monday.substring(monday.lastIndexOf('/') + 1), null);
    assertTrue(rita.get(monday + "/reviews").json().path("openingUnreviewed").asBoolean());
    List<String> breaches = new ArrayList<>();
    analyst.get(monday).json().get("exceptions").forEach(e -> breaches.add(e.get("id").asText()));
    assertEquals(201, decide(rita, monday, version(rita, monday), "APPROVE", breaches, "Fine").status());
    String seen = version(rita, monday);
    rejected(rita, friday);
    refused(412, "REVIEW_CHANGED", rita.send(monday + "/publications", key(), seen, Map.of()));
    refused(409, "OPENING_REJECTED",
        rita.send(monday + "/publications", key(), version(rita, monday), Map.of()));
    assertEquals(0, count("publication"));
  }

  @Test
  void aPublishedReportSaysWhenItsOpeningWasRejected() throws Exception {
    String friday = calculated(dir);
    publish(calculated(nextDay));
    assertFalse(publishedList().get(0).path("openingRejected").asBoolean());
    rejected(reviewer(), friday);
    assertTrue(publishedList().get(0).path("openingRejected").asBoolean());

    replace("prices-closing.csv", "243.36", "243.40");
    calculated(dir);
    assertFalse(publishedList().get(0).path("openingRejected").asBoolean(), "it was corrected instead");
    assertTrue(publishedList().get(0).path("openingSuperseded").asBoolean());
  }

  @Test
  void aPolicyRecordedInTheFutureIsNotRegistered() throws Exception {
    long before = count("book_reference");
    editPolicy(p -> p.put("version", "2").put("max_weight", "0.50").put("recorded_at", "2205-01-04T07:00:00Z"));
    assertEquals(2, register("policy", dir.resolve("policy.json")));
    assertEquals(before, count("book_reference"));
  }

  /** An import by hand is calculated by hand, so someone has to notice if nobody does it. */
  @Test
  void anImportThatNobodyCalculatesIsReported(@TempDir Path inbox) throws Exception {
    Instant now = Instant.now();
    at(now).set(ORGANISATION, BOOK, SourceFile.read(EXAMPLES.resolve("batches/calendar.json")),
        LocalDate.parse("2025-01-03"), Duration.ofHours(6), inbox);
    ObjectNode wanted = imported(dir);
    for (boolean correction : new boolean[] {false, true}) {
      at(Instant.now().plusSeconds(14 * 60)).check();
      assertEquals(0, count(WAITING), "someone may be about to do it");
      at(Instant.now().plusSeconds(16 * 60)).check();
      assertEquals(1, count(WAITING), "correction: " + correction);
      assertTrue(analyst.get("/v1/books/" + bookId + "/waiting").json().get("incidents").toString()
          .contains("IMPORT_WAITING"));
      finished(accepted(analyst.submit(key(), wanted.put("bookRevision", bookRevision()))));
      at(Instant.now().plusSeconds(16 * 60)).check();
      assertEquals(0, count(WAITING));
      if (!correction) {
        replace("prices-closing.csv", "243.36", "243.40");
        wanted = imported(dir);
      }
    }
  }

  private static final String WAITING =
      "incident where kind = 'IMPORT_WAITING' and session = '2025-01-03' and resolved_at is null";

  private ScheduleService at(Instant now) {
    return new ScheduleService(Database.from(environment), Clock.fixed(now, ZoneOffset.UTC));
  }

  // The review of 4330cbf..9323edb.

  /** Atlas cannot tell a correction from the same files imported again, so only an approval counts. */
  @Test
  void aNewRevisionAloneDoesNotLiftARejection() throws Exception {
    String friday = calculated(dir);
    calculated(nextDay);
    Session rita = reviewer();
    rejected(rita, friday);
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T08:00:01Z"));
    String again = calculated(dir);
    String monday = calculated(nextDay);
    assertEquals(List.of("OPENING_REJECTED"), reasons(analyst, runPath(monday), "SUBMIT"));
    assertFalse(status().hasNonNull("lastReadySession"));
    submitted(again, null);
    assertEquals(List.of("OPENING_REJECTED"), reasons(analyst, runPath(monday), "SUBMIT"));
    String path = runPath(again);
    assertEquals(201, decide(rita, path, version(rita, path), "APPROVE", List.of("x1"), "Agreed").status());
    assertEquals(List.of(), reasons(analyst, runPath(monday), "SUBMIT"));
  }

  @Test
  void rejectingAReplacedRunDoesNotHoldWhatOpensFromAnApprovedOne() throws Exception {
    String old = calculated(dir);
    submitted(old, null);
    replace("prices-closing.csv", "243.36", "243.40");
    String corrected = calculated(dir);
    replaceInNextDay("prices-opening.csv", "243.36", "243.40");
    String monday = calculated(nextDay);
    submitted(corrected, null);
    Session rita = reviewer();
    String path = runPath(corrected);
    assertEquals(201, decide(rita, path, version(rita, path), "APPROVE", List.of("x1"), "Agreed").status());
    path = runPath(old);
    assertEquals(201, decide(rita, path, version(rita, path), "REJECT", List.of(), "Replaced").status());
    assertEquals(List.of(), reasons(analyst, runPath(monday), "SUBMIT"));
  }

  @Test
  void aFilterThatCannotMatchIsTheCallersMistake() throws Exception {
    for (String query : List.of("submittedBy=%00", "submittedBy=ana%00",
        "cursor=0_%2B999999999-01-01_00000000-0000-0000-0000-000000000000",
        "cursor=0_-0001-01-01_00000000-0000-0000-0000-000000000000")) {
      assertEquals(400, analyst.get("/v1/books/" + bookId + "/runs?" + query).status(), query);
    }
  }

  // The review of 4330cbf..34929f6.

  /** Stored the way a version without the limits did it: 100,000 spare instruments and a calendar of over 1 MB. */
  @Test
  void whatWasAcceptedBeforeALimitStaysReadable() throws Exception {
    String calendar = Files.readString(dir.resolve("calendar.json")).replace("example-1", "example-9");
    Files.writeString(dir.resolve("calendar.json"), calendar + " ".repeat(1024 * 1024));
    StringBuilder spare = new StringBuilder(Files.readString(dir.resolve("instruments.csv")));
    for (int i = 0; i < 100_000; i++) {
      spare.append("SPARE%06d,S%d,XNAS,USD,USD,2020-01-01,\n".formatted(i, i));
    }
    supply("instruments.csv", spare.toString(), 100_001);
    pin(dir, (ObjectNode) JSON.readTree(dir.resolve("manifest.json").toFile()));
    assertEquals(2, register("calendar", dir.resolve("calendar.json")));
    refused(422, "INVALID_MANIFEST", operations.upload(key(), dir));

    SourceFile manifest = SourceFile.read(dir.resolve("manifest.json"));
    Map<String, SourceFile> files = new HashMap<>();
    try (var folder = Files.list(dir)) {
      for (Path f : folder.filter(f -> !f.endsWith("manifest.json")).toList()) {
        files.put(f.getFileName().toString(), SourceFile.read(f));
      }
    }
    String id = Database.from(environment).inTransaction(c -> {
      BookKey book = RunStore.lockBook(c, ORGANISATION, BOOK).orElseThrow();
      ReferenceStore.insert(c, book, ReferenceStore.Kind.CALENDAR,
          new Reference("XNYS", "example-9", files.get("calendar.json")));
      return BookStore.storeManifest(c, book, manifest, files, "olga", null).toString();
    });
    String run = accepted(analyst.submit(key(), JSON.createObjectNode().put("manifestId", id)
        .put("openingDate", "2025-01-02").put("closingDate", "2025-01-03")
        .put("knowledgeCutoff", "2025-01-04T08:00:00Z").put("bookRevision", bookRevision())));
    assertEquals("READY_FOR_REVIEW", finished(run).get("data").asText());
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
    assertEquals(0, atlas("recheck", run).exit());
    assertEquals(run, historyOf(run).get("run_id").asText());
    assertEquals(200, analyst.get(runPath(run) + "/bridge").status());
    refused(422, "INVALID_MANIFEST", operations.preview(dir));
    assertEquals(2, atlas("submit", dir.resolve("manifest.json").toString()).exit());
  }

  /** Approving lifts the hold on later sessions, so nobody should do it without knowing what was turned down. */
  @Test
  void aNewRevisionShowsThatTheOneBeforeWasRejected() throws Exception {
    String friday = calculated(dir);
    Session rita = reviewer();
    submitted(friday, null);
    assertNull(earlierRejection(rita, friday));
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T08:00:01Z"));
    String again = calculated(dir);
    submitted(again, null);
    String path = runPath(again);
    String seen = version(rita, path);
    String old = runPath(friday);
    assertEquals(201, decide(rita, old, version(rita, old), "REJECT", List.of(), "The price is wrong").status());
    JsonNode earlier = earlierRejection(rita, again);
    assertEquals(friday, earlier.get("runId").asText());
    assertEquals(1, earlier.get("revision").asInt());
    assertEquals("rita", earlier.get("actor").asText());
    assertEquals("The price is wrong", earlier.get("comment").asText());
    refused(412, "REVIEW_CHANGED", decide(rita, path, seen, "APPROVE", List.of("x1"), "Agreed"));
    assertNull(earlierRejection(rita, friday), "it is its own decision");

    assertEquals(201, decide(rita, path, version(rita, path), "APPROVE", List.of("x1"), "Checked").status());
    editManifest(m -> m.put("knowledge_cutoff", "2025-01-04T08:00:02Z"));
    String third = calculated(dir);
    assertNull(earlierRejection(rita, third), "approved since");
  }

  private JsonNode earlierRejection(Session who, String run) throws Exception {
    Reply r = who.get(runPath(run) + "/reviews");
    assertEquals(200, r.status());
    return r.json().get("earlierRejection");
  }
}
