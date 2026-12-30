package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** D3. A second person decides on exactly what they saw, and a report is published once. */
class ReviewIT extends ApiTestBase {
  private Session reviewer;

  @BeforeEach
  void signInReviewer() throws Exception {
    grant("rita", "REVIEWER");
    reviewer = new Session("rita");
  }

  private String submitted(String run) throws Exception {
    String path = runPath(run);
    Reply r = decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), null);
    assertEquals(201, r.status(), () -> new String(r.body(), StandardCharsets.UTF_8));
    return path;
  }

  private String state(String path) throws Exception {
    return analyst.get(path).json().get("review").asText();
  }

  private static List<String> reasons(Session who, String path, String action) throws Exception {
    List<String> codes = new ArrayList<>();
    for (JsonNode d : who.get(path + "/reviews").json().get("decisions")) {
      if (d.get("action").asText().equals(action)) {
        d.get("reasons").forEach(r -> codes.add(r.get("code").asText()));
        assertEquals(codes.isEmpty(), d.get("allowed").asBoolean());
      }
    }
    return codes;
  }

  private static void refused(int status, String code, Reply reply) {
    assertEquals(status + " " + code, reply.status() + " " + reply.code());
  }

  /** The D3 demonstration, part one. */
  @Test
  void twoPeopleApproveABreachAndItStaysVisibleInWhatIsPublished() throws Exception {
    String run = calculated(dir);
    byte[] stored = analyst.get(runPath(run) + "/report").body();
    assertEquals("DRAFT", state(runPath(run)));
    String path = submitted(run);
    assertEquals("SUBMITTED", state(path));
    String seen = version(reviewer, path);

    refused(422, "BREACHES_NOT_ACKNOWLEDGED", decide(reviewer, path, seen, "APPROVE", List.of(), "Fine"));
    refused(422, "BREACHES_NOT_ACKNOWLEDGED", decide(reviewer, path, seen, "APPROVE", List.of("x1", "x2"), "Fine"));
    refused(422, "BREACHES_NOT_ACKNOWLEDGED", decide(reviewer, path, seen, "APPROVE", List.of("x1", "x1"), "Fine"));
    refused(422, "COMMENT_REQUIRED", decide(reviewer, path, seen, "APPROVE", List.of("x1"), null));
    assertEquals(400, decide(reviewer, path, seen, "APPROVE", List.of("x1"), " ").status());
    assertEquals(400, decide(reviewer, path, seen, "PUBLISH", List.of(), "Fine").status());
    assertEquals("SUBMITTED", state(path));

    String comment = "Escalated to <script>alert(1)</script> & co";
    assertEquals(201, decide(reviewer, path, seen, "APPROVE", List.of("x1"), comment).status());
    assertEquals("APPROVED", state(path));
    Reply published = reviewer.send(path + "/publications", key(), version(reviewer, path), Map.of());
    assertEquals(201, published.status());
    assertEquals("PUBLISHED", state(path));
    assertEquals("BREACH", analyst.get(path).json().get("risk").asText());

    String base = path + "/publications/" + published.json().get("id").asText();
    Reply json = reviewer.get(base + "/report.json");
    assertEquals(published.json().get("jsonSha256").asText(), sha256(json.body()));
    assertEquals("75", new BigDecimal(json.json().get("max_weight").asText()).movePointRight(2)
        .stripTrailingZeros().toPlainString());
    assertEquals("28485.16", json.json().get("value").get("closing_gbp").asText());
    assertEquals("rita", json.json().get("unresolved_breaches").get(0).get("acknowledged_by").asText());
    assertEquals(comment, json.json().get("reviews").get(1).get("comment").asText());
    assertEquals("UNVERIFIED", json.json().get("external_valuation").asText());
    assertEquals(sha256(stored), json.json().get("calculation_report_sha256").asText());
    assertEquals(JSON.readTree(stored), json.json().get("calculation_report"));

    Reply page = reviewer.get(base + "/report.html");
    String html = new String(page.body(), StandardCharsets.UTF_8);
    assertEquals(published.json().get("htmlSha256").asText(), sha256(page.body()));
    for (String shown : List.of("Unresolved limit breach", "is 75.73% of the book", "73.03 basis points", "External valuation unverified",
        "28,485.16", "−11.91", "22,962.24", "not an official fund valuation", "&lt;script&gt;")) {
      assertTrue(html.contains(shown), shown);
    }
    assertFalse(html.contains("<script"));
    List<String> policies = page.raw().headers().allValues("Content-Security-Policy");
    assertEquals(1, policies.size());
    assertTrue(policies.getFirst().startsWith("default-src 'none'") && policies.getFirst().endsWith("sandbox"));
    assertEquals(3, count("report_access"));
    for (String table : List.of("review_event", "publication", "artifact", "report_access")) {
      assertThrows(SQLException.class, () -> sql("delete from " + table), table);
    }
  }

  /** The D3 demonstration, part two. The reviewer looked, then a correction arrived. */
  @Test
  void aStaleReviewIsRejected() throws Exception {
    String path = submitted(calculated(dir));
    String seen = version(reviewer, path);

    replace("prices-closing.csv", "243.36", "243.40");
    var correction = imported(dir);
    refused(412, "REVIEW_CHANGED", decide(reviewer, path, seen, "APPROVE", List.of("x1"), "Fine"));
    refused(409, "CORRECTION_WAITING",
        decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Fine"));

    String second = accepted(analyst.submit(key(), correction));
    finished(second);
    refused(412, "REVIEW_CHANGED", decide(reviewer, path, seen, "APPROVE", List.of("x1"), "Fine"));
    refused(409, "RUN_SUPERSEDED",
        decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Fine"));
    assertEquals("SUBMITTED", state(path), "the earlier decision is kept");
    assertEquals("DRAFT", state(runPath(second)));
    assertEquals(1, count("review_event"));

    refused(428, "PRECONDITION_REQUIRED", decide(reviewer, path, null, "REJECT", List.of(), "Old"));
    assertEquals(400, decide(reviewer, path, "*", "REJECT", List.of(), "Old").status());
    assertEquals(201, decide(reviewer, path, version(reviewer, path), "REJECT", List.of(), "Old").status());
  }

  /** The first version was right after all. It comes back as a new revision that has to be reviewed again. */
  @Test
  void theOriginalFilesCanBecomeCurrentAgain() throws Exception {
    ObjectNode original = imported(dir);
    String first = accepted(analyst.submit(key(), original));
    byte[] report = report(first);
    submitted(first);
    assertEquals(original.get("manifestId"), imported(dir).get("manifestId"), "nothing has replaced it yet");

    replace("prices-closing.csv", "243.36", "243.40");
    String wrong = calculated(dir);
    copyAgain();
    String importKey = key();
    Reply again = operations.post("/manifests", importKey, dir, "The first price was right");
    assertEquals(201, again.status());
    String repeated = again.json().get("manifestId").asText();
    assertNotEquals(original.get("manifestId").asText(), repeated);
    assertEquals(again.json(), operations.post("/manifests", importKey, dir, "The first price was right").json());
    ObjectNode wanted = imported(dir);
    assertEquals(repeated, wanted.get("manifestId").asText(), "it is waiting already");
    JsonNode waiting = analyst.get("/v1/books/" + bookId + "/waiting").json().get("imports");
    assertEquals(1, waiting.size());
    assertTrue(waiting.get(0).get("repeated").asBoolean());
    assertEquals("The first price was right", waiting.get(0).get("reason").asText());

    // A late retry for the first import must not bring anything back.
    assertEquals(first, accepted(analyst.submit(key(), original)));
    assertEquals(2, count("run"));

    List<String> made = new ArrayList<>();
    Callable<Reply> submission = () -> analyst.submit(key(), wanted);
    for (Reply r : together(List.of(submission, submission))) {
      made.add(accepted(r));
    }
    assertEquals(made.get(0), made.get(1));
    JsonNode third = finished(made.getFirst());
    assertEquals(3, third.get("revision").asInt());
    assertEquals(wrong, third.get("supersedes").asText());
    assertEquals("DRAFT", third.get("review").asText());
    assertEquals("SUBMITTED", state(runPath(first)));
    assertArrayEquals(report, report(made.getFirst()));
    assertEquals(3, analyst.get(runPath(first) + "/history").json().get("items").size());
    assertEquals("The first price was right", analyst.get(runPath(made.getFirst()) + "/changes?since=" + wrong)
        .json().get("afterImport").get("reason").asText());

    publish(made.getFirst());
  }

  private byte[] report(String run) throws Exception {
    finished(run);
    return analyst.get(runPath(run) + "/report").body();
  }

  /** Any accepted run moves the book on, so what the reviewer saw of the book is no longer current. */
  @Test
  void anotherSessionOfTheBookAlsoMakesAReviewStale() throws Exception {
    String path = submitted(calculated(dir));
    String seen = version(reviewer, path);
    calculated(nextDay);
    refused(412, "REVIEW_CHANGED", decide(reviewer, path, seen, "APPROVE", List.of("x1"), "Fine"));
    assertEquals(201,
        decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Looked again").status());
  }

  @Test
  void nobodyApprovesTheirOwnWork() throws Exception {
    grant("ana", "REVIEWER");
    grant("bo", "ANALYST");
    String run = calculated(dir);
    String path = submitted(run);
    assertEquals(List.of("SECOND_PERSON_REQUIRED"), reasons(analyst, path, "APPROVE"));
    refused(403, "SECOND_PERSON_REQUIRED",
        decide(analyst, path, version(analyst, path), "APPROVE", List.of("x1"), "Mine"));

    // Someone else submitting it does not make the calculation anyone else's.
    assertEquals(201, decide(reviewer, path, version(reviewer, path), "REJECT", List.of(), "Explain").status());
    Session bo = new Session("bo");
    refused(422, "COMMENT_REQUIRED", decide(bo, path, version(bo, path), "SUBMIT", List.of(), null));
    assertEquals(201, decide(bo, path, version(bo, path), "SUBMIT", List.of(), "Explained").status());
    refused(403, "SECOND_PERSON_REQUIRED",
        decide(analyst, path, version(analyst, path), "APPROVE", List.of("x1"), "Mine"));
    assertEquals(201, decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Clear").status());
    assertEquals(4, analyst.get(path + "/reviews").json().get("events").size());
  }

  @Test
  void onlyTheRightRoleDecidesAndOnlyInOrder() throws Exception {
    String path = runPath(calculated(dir));
    refused(403, "ROLE_REQUIRED", decide(reviewer, path, version(reviewer, path), "SUBMIT", List.of(), null));
    refused(403, "ROLE_REQUIRED", decide(operations, path, version(operations, path), "SUBMIT", List.of(), null));
    refused(409, "INVALID_TRANSITION",
        decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Early"));
    refused(409, "INVALID_TRANSITION",
        reviewer.send(path + "/publications", key(), version(reviewer, path), Map.of()));
    submitted(path.substring(path.lastIndexOf('/') + 1));
    refused(403, "ROLE_REQUIRED",
        decide(analyst, path, version(analyst, path), "APPROVE", List.of("x1"), "Mine"));
    refused(403, "ROLE_REQUIRED",
        analyst.send(path + "/publications", key(), version(analyst, path), Map.of()));
    assertEquals(201, decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Yes").status());
    refused(409, "INVALID_TRANSITION",
        decide(reviewer, path, version(reviewer, path), "REJECT", List.of(), "No"));
    assertEquals(404, new Session("stranger").get(path + "/reviews").status());
  }

  @Test
  void aBlockedRunCannotBeSubmittedAndTheReasonIsGiven() throws Exception {
    replace("control-cash.csv", "8579.00", "8578.00");
    String path = runPath(calculated(dir));
    assertEquals(List.of("NOT_READY"), reasons(analyst, path, "SUBMIT"));
    refused(409, "NOT_READY", decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), "Please"));
    assertEquals(0, count("review_event"));
  }

  @Test
  void aRunThatOpensFromACorrectedCloseCannotBePublished() throws Exception {
    calculated(dir);
    String path = submitted(calculated(nextDay));
    List<String> ids = new ArrayList<>();
    for (JsonNode e : analyst.get(path).json().get("exceptions")) {
      ids.add(e.get("id").asText());
    }
    assertEquals(201, decide(reviewer, path, version(reviewer, path), "APPROVE", ids, "Fine").status());
    replace("activity.csv", ",1000", ",1000.00");
    calculated(dir);
    refused(409, "OPENING_SUPERSEDED",
        reviewer.send(path + "/publications", key(), version(reviewer, path), Map.of()));
    assertEquals(0, count("publication"));
  }

  @Test
  void racingReviewersAndPublishersLeaveOneOfEach() throws Exception {
    grant("rob", "REVIEWER");
    Session rob = new Session("rob");
    String path = submitted(calculated(dir));
    String seen = version(reviewer, path);
    List<Integer> decided = statuses(
        () -> decide(reviewer, path, seen, "APPROVE", List.of("x1"), "Yes"),
        () -> decide(rob, path, seen, "REJECT", List.of(), "No"));
    assertEquals(List.of(201, 412), decided);
    if (state(path).equals("REJECTED")) {
      assertEquals(201, decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), "Again").status());
      assertEquals(201, decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Yes").status());
    }
    String approved = version(reviewer, path);
    assertEquals(List.of(201, 412), statuses(
        () -> reviewer.send(path + "/publications", key(), approved, Map.of()),
        () -> rob.send(path + "/publications", key(), approved, Map.of())));
    assertEquals(1, count("publication"));
    refused(409, "INVALID_TRANSITION",
        reviewer.send(path + "/publications", key(), version(reviewer, path), Map.of()));
  }

  private static List<Integer> statuses(Callable<Reply> one, Callable<Reply> other) throws Exception {
    List<Integer> statuses = new ArrayList<>();
    for (Reply r : together(List.of(one, other))) {
      statuses.add(r.status());
    }
    statuses.sort(null);
    return statuses;
  }

  /** The database fails after the files are written. Nothing is left, and the same request then succeeds once. */
  @Test
  void anInterruptedPublicationLeavesNothingAndCanBeRetried() throws Exception {
    String path = submitted(calculated(dir));
    assertEquals(201, decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Yes").status());
    sql("create function fail() returns trigger language plpgsql as $$ begin raise exception 'stop'; end $$");
    sql("create trigger fail before insert on publication for each row execute function fail()");
    String key = key();
    String seen = version(reviewer, path);
    assertEquals(500, reviewer.send(path + "/publications", key, seen, Map.of()).status());
    assertEquals(0, count("artifact"));
    assertEquals("APPROVED", state(path));

    sql("drop trigger fail on publication");
    Reply first = reviewer.send(path + "/publications", key, seen, Map.of());
    assertEquals(201, first.status());
    Reply again = reviewer.send(path + "/publications", key, seen, Map.of());
    assertEquals(first.json(), again.json());
    assertEquals(1, count("publication"));
    assertEquals(2, count("artifact"));
    refused(409, "IDEMPOTENCY_KEY_REUSED", reviewer.send(path + "/publications", key, "\"other\"", Map.of()));
  }

  @Test
  void aPortfolioManagerSeesPublishedReportsAndNothingElse() throws Exception {
    grant("mo", "PORTFOLIO_MANAGER");
    Session manager = new Session("mo");
    String list = "/v1/books/" + bookId + "/publications";
    String run = calculated(dir);
    assertTrue(manager.get(list).json().get("items").isEmpty());
    String id = publish(run);
    String base = runPath(run) + "/publications/" + id;
    JsonNode item = manager.get(list).json().get("items").get(0);
    assertEquals(id, item.get("id").asText());
    byte[] original = manager.get(base + "/report.json").body();
    assertEquals(200, manager.get(base + "/report.html").status());
    for (String part : List.of("", "/report", "/reviews", "/bridge", "/exceptions")) {
      assertEquals(404, manager.get(runPath(run) + part).status(), part);
    }
    assertEquals(404, new Session("stranger").get(list).status());
    assertEquals(404, manager.get(runPath(UUID.randomUUID().toString()) + "/publications/" + id).status());

    // A correction keeps the original and says that it has been replaced.
    replace("prices-closing.csv", "243.36", "243.40");
    String second = calculated(dir);
    JsonNode notice = manager.get(base).json();
    assertTrue(notice.get("superseded").asBoolean());
    assertFalse(notice.has("replacementId"));
    String replacement = publish(second);
    assertNotEquals(id, replacement);
    assertEquals(replacement, manager.get(base).json().get("replacementId").asText());
    assertArrayEquals(original, manager.get(base + "/report.json").body());

    JsonNode page = manager.get(list + "?limit=1").json();
    assertEquals(replacement, page.get("items").get(0).get("id").asText());
    JsonNode next = manager.get(list + "?limit=1&cursor=" + page.get("nextCursor").asText()).json();
    assertEquals(id, next.get("items").get(0).get("id").asText());

    assertEquals(0, atlas("revoke", ORGANISATION, BOOK, "mo", "PORTFOLIO_MANAGER").exit());
    assertEquals(404, manager.get(base + "/report.html").status());
  }

  @Test
  void theQueueFindsWhatWaitsForAReviewer() throws Exception {
    String path = submitted(calculated(dir));
    String queue = "/v1/books/" + bookId + "/runs?review=";
    assertEquals(1, reviewer.get(queue + "SUBMITTED").json().get("items").size());
    assertEquals(0, reviewer.get(queue + "DRAFT").json().get("items").size());
    assertEquals(400, reviewer.get(queue + "MAYBE").status());
    assertEquals("SUBMITTED", state(path));
  }
}
