package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.http.Server;
import atlas.adapters.http.Sessions;
import atlas.domain.InvalidInputException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** C2 and D2. The HTTP contract. */
class ApiIT extends ApiTestBase {
  @Test
  void aSetIsImportedCalculatedAndReadBack() throws Exception {
    Reply submitted = analyst.submit(key(), imported(dir));
    String run = accepted(submitted);
    assertEquals(runPath(run), submitted.json().get("statusUrl").asText());
    assertEquals(runPath(run), submitted.raw().headers().firstValue("Location").orElseThrow());

    JsonNode summary = finished(run);
    JsonNode expected = close().json();
    assertEquals("SUCCEEDED", summary.get("job").asText());
    assertEquals(expected.get("status").asText(), summary.get("data").asText());
    assertEquals(expected.get("risk_status").asText(), summary.get("risk").asText());
    assertEquals(expected.get("closing_gbp").asText(), summary.get("closingValue").asText());
    assertEquals(expected.get("pnl_gbp").asText(), summary.get("pnl").asText());
    assertEquals("DRAFT", summary.get("review").asText());
    assertEquals("ana", summary.get("submittedBy").asText());
    assertTrue(summary.get("closingValue").isTextual(), "amounts are strings");

    assertArrayEquals(atlas("show", run).text().getBytes(StandardCharsets.UTF_8),
        analyst.get(runPath(run) + "/report").body());
    assertEquals(expected.get("holdings").size(), analyst.get(runPath(run) + "/holdings").json().get("items").size());
    assertEquals(expected.get("drivers_gbp").get("market"),
        analyst.get(runPath(run) + "/drivers").json().get("market"));
    assertEquals(summary.get("exceptions"), analyst.get(runPath(run) + "/exceptions").json().get("items"));
    assertFalse(analyst.get(runPath(run) + "/inputs").json().get("files").isEmpty());
  }

  /** The C2 demonstration, part one. */
  @Test
  void racingSubmissionsOfTheSameInputsMakeOneRun() throws Exception {
    ObjectNode body = imported(dir);
    String sameKey = key();
    List<Callable<Reply>> requests = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      requests.add(() -> analyst.submit(sameKey, body));
      requests.add(() -> analyst.submit(key(), body));
    }
    Set<String> runs = new TreeSet<>();
    for (Reply r : together(requests)) {
      runs.add(accepted(r));
    }
    assertEquals(1, runs.size());
    assertEquals(1, count("run"));
    assertEquals(1, count("job"));
    finished(runs.iterator().next());
    assertEquals(1, count("run_result"));
  }

  /** Both people saw the same book. Only one can be right about it, so the other must look again. */
  @Test
  void racingSubmissionsOfDifferentInputsAcceptOneAndTellTheOther() throws Exception {
    ObjectNode first = imported(dir);
    replace("prices-closing.csv", "243.36", "243.40");
    ObjectNode second = imported(dir);
    List<Integer> statuses = new ArrayList<>();
    for (Reply r : together(List.<Callable<Reply>>of(
        () -> analyst.submit(key(), first), () -> analyst.submit(key(), second)))) {
      statuses.add(r.status());
      if (r.status() != 202) {
        assertEquals("BOOK_REVISION_STALE", r.code());
      }
    }
    statuses.sort(null);
    assertEquals(List.of(202, 409), statuses);
    assertEquals(1, count("run"));
  }

  @Test
  void aRetryGetsItsFirstAnswerEvenAfterTheBookMovedOn() throws Exception {
    ObjectNode body = imported(dir);
    String key = key();
    String run = accepted(analyst.submit(key, body));
    replace("prices-closing.csv", "243.36", "243.40");
    String corrected = accepted(analyst.submit(key(), imported(dir)));
    assertNotEquals(run, corrected);

    assertEquals(run, accepted(analyst.submit(key, body)));
    assertEquals(2, count("run"));
    finished(corrected);
    assertEquals(corrected, finished(run).get("supersededBy").asText());
    assertEquals(2, analyst.get(runPath(run) + "/history").json().get("items").size());

    Reply changed = analyst.submit(key, body.deepCopy().put("bookRevision", 99));
    assertEquals(409, changed.status());
    assertEquals("IDEMPOTENCY_KEY_REUSED", changed.code());
  }

  @Test
  void importsCanBeRetriedToo() throws Exception {
    String key = key();
    JsonNode first = operations.upload(key, dir).json();
    assertEquals(first, operations.upload(key, dir).json());
    assertEquals(first, operations.upload(key(), dir).json());
    assertEquals(1, count("manifest"));
    replace("prices-closing.csv", "243.36", "243.40");
    assertEquals("IDEMPOTENCY_KEY_REUSED", operations.upload(key, dir).code());
  }

  @Test
  void aRefusedSetIsExplainedRowByRowAndNotStored() throws Exception {
    Reply r = operations.upload(key(), EXAMPLES.resolve("batches-rejected"));
    assertEquals(422, r.status());
    assertEquals("BASIS_MISMATCH", r.code());
    assertEquals(2, r.json().get("problems").size());
    assertTrue(r.json().get("row").isInt());
    assertEquals(r.raw().headers().firstValue("X-Trace-Id").orElseThrow(), r.json().get("traceId").asText());

    Files.writeString(dir.resolve("extra.csv"), "not in the manifest");
    assertEquals("UNEXPECTED_FILE", operations.upload(key(), dir).code());
    Files.delete(dir.resolve("extra.csv"));
    Files.delete(dir.resolve("activity.csv"));
    assertEquals("UNREADABLE_FILE", operations.upload(key(), dir).code());
    assertEquals(0, count("manifest"));
    assertEquals(REGISTERED, count("source_file"));
    assertEquals(0, count("request_receipt"));
  }

  @Test
  void aRunRequestMustMatchItsManifest() throws Exception {
    ObjectNode body = imported(dir);
    assertEquals("MANIFEST_MISMATCH", analyst.submit(key(), body.deepCopy().put("closingDate", "2025-01-06")).code());
    assertEquals("UNKNOWN_MANIFEST",
        analyst.submit(key(), body.deepCopy().put("manifestId", UUID.randomUUID().toString())).code());
    ObjectNode incomplete = body.deepCopy();
    incomplete.remove("bookRevision");
    assertEquals(400, analyst.submit(key(), incomplete).status());
    assertEquals(400, analyst.submit(key(), body.deepCopy().put("actor", "olga")).status(), "unknown field");
    assertEquals(400, analyst.submit(null, body).status(), "no Idempotency-Key");
    assertEquals(400, analyst.submit("has space", body).status());
    assertEquals(0, count("run"));
  }

  @Test
  void eachRoleCanDoOnlyWhatTheContractAllows() throws Exception {
    ObjectNode body = imported(dir);
    assertEquals(403, analyst.upload(key(), dir).status());
    assertEquals(403, operations.submit(key(), body).status());
    String run = accepted(analyst.submit(key(), body));
    finished(run);

    grant("rita", "REVIEWER");
    Session reviewer = new Session("rita");
    assertEquals(403, reviewer.upload(key(), dir).status());
    assertEquals(403, reviewer.submit(key(), body).status());
    assertEquals(200, reviewer.get(runPath(run)).status());
    assertEquals(200, operations.get(runPath(run) + "/holdings").status());

    // Nothing is published yet, so a portfolio manager sees the book but no runs.
    grant("pia", "PORTFOLIO_MANAGER");
    Session manager = new Session("pia");
    assertEquals(1, manager.get("/v1/books").json().get("items").size());
    assertEquals(0, manager.get("/v1/books/" + bookId + "/runs").json().get("items").size());
    for (String part : List.of("", "/report", "/holdings", "/exceptions", "/drivers", "/inputs", "/history")) {
      assertEquals(404, manager.get(runPath(run) + part).status(), part);
    }
    assertEquals(403, manager.submit(key(), body).status());
  }

  @Test
  void anInaccessibleBookLooksLikeOneThatDoesNotExist() throws Exception {
    ObjectNode body = imported(dir);
    String run = accepted(analyst.submit(key(), body));
    finished(run);
    Session stranger = new Session("sam");
    assertEquals(0, stranger.get("/v1/books").json().get("items").size());
    String missingBook = "/v1/books/" + UUID.randomUUID() + "/runs";
    for (String path : List.of("/v1/books/" + bookId + "/runs", runPath(run), runPath(run) + "/report",
        runPath(run) + "/holdings", runPath(run) + "/exceptions", runPath(run) + "/drivers",
        runPath(run) + "/inputs", runPath(run) + "/history", missingBook)) {
      Reply r = stranger.get(path);
      assertEquals(404, r.status(), path);
      assertEquals("There is no such book or run", r.json().get("message").asText());
    }
    assertEquals(404, stranger.submit(key(), body).status());
    assertEquals(404, stranger.upload(key(), dir).status());

    // A real run asked for through another book the person can see.
    atlas("register", ORGANISATION, "Second");
    atlas("grant", ORGANISATION, "Second", "sam", "ANALYST");
    String second = stranger.get("/v1/books").json().get("items").get(0).get("id").asText();
    assertEquals(404, stranger.get("/v1/books/" + second + "/runs/" + run).status());
    assertEquals(404, analyst.get("/v1/books/" + second + "/runs").status());
  }

  /** Permission comes before the receipt, or a retry would leak the earlier answer. */
  @Test
  void aRevokedGrantStopsTheNextRequestIncludingRetries() throws Exception {
    ObjectNode body = imported(dir);
    String key = key();
    String run = accepted(analyst.submit(key, body));
    assertEquals(0, atlas("revoke", ORGANISATION, BOOK, "ana", "ANALYST").exit());
    assertEquals(404, analyst.submit(key, body).status());
    assertEquals(404, analyst.get(runPath(run)).status());
    assertEquals(2, atlas("revoke", ORGANISATION, BOOK, "ana", "ANALYST").exit());
    grant("ana", "ANALYST");
    assertEquals(run, accepted(analyst.submit(key, body)));
  }

  @Test
  void aSessionIsRequiredAndCanEnd() throws Exception {
    ObjectNode body = imported(dir);
    Session nobody = new Session();
    assertEquals(401, nobody.get("/v1/books").status());
    assertEquals("SIGN_IN_REQUIRED", nobody.get("/v1/books").code());
    assertEquals(401, nobody.get("/v3/api-docs").status());

    Sessions.expireAll(server);
    assertEquals(401, analyst.get("/v1/books").status());
    assertNotEquals(202, analyst.submit(key(), body).status());
    assertEquals(0, count("run"));
  }

  @Test
  void aChangeNeedsTheCsrfToken() throws Exception {
    ObjectNode body = imported(dir);
    Reply r = analyst.send(analyst.request("/v1/books/" + bookId + "/runs").header("Idempotency-Key", key())
        .header("Content-Type", "application/json").POST(BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))));
    assertEquals(403, r.status());
    assertEquals("CSRF_TOKEN_REQUIRED", r.code());
    assertEquals(0, count("run"));
    assertEquals(204, analyst.send(analyst.mutation("/logout", null).POST(BodyPublishers.noBody())).status());
    assertEquals(401, analyst.get("/v1/books").status());
  }

  @Test
  void runsArePagedAndFiltered() throws Exception {
    String day1 = accepted(analyst.submit(key(), imported(dir)));
    String day2 = accepted(analyst.submit(key(), imported(nextDay)));
    finished(day1);
    finished(day2);
    String runs = "/v1/books/" + bookId + "/runs";
    JsonNode first = analyst.get(runs + "?limit=1").json();
    assertEquals(day2, first.get("items").get(0).get("id").asText(), "newest first");
    JsonNode last = analyst.get(runs + "?limit=1&cursor=" + first.get("nextCursor").asText()).json();
    assertEquals(day1, last.get("items").get(0).get("id").asText());
    assertFalse(last.has("nextCursor"));
    assertEquals(2, analyst.get(runs + "?data=READY_FOR_REVIEW").json().get("items").size());
    assertEquals(0, analyst.get(runs + "?data=BLOCKED").json().get("items").size());
    for (String bad : List.of("limit=0", "limit=101", "limit=x", "cursor=x", "cursor=0_2025-01-03_x", "risk=x", "from=x",
        "order=x")) {
      assertEquals(400, analyst.get(runs + "?" + bad).status(), bad);
    }
  }

  /** The D1 queue. A blocked older session matters more than a clean newer one. */
  @Test
  void urgentRunsComeFirstWhenAskedFor() throws Exception {
    String day2 = accepted(analyst.submit(key(), imported(nextDay)));
    String day1 = accepted(analyst.submit(key(), imported(EXAMPLES.resolve("batches-cash-break"))));
    assertEquals("READY_FOR_REVIEW", finished(day2).get("data").asText());
    assertEquals("BLOCKED", finished(day1).get("data").asText());
    String runs = "/v1/books/" + bookId + "/runs?limit=1";
    assertEquals(day2, analyst.get(runs).json().get("items").get(0).get("id").asText());

    JsonNode first = analyst.get(runs + "&order=attention").json();
    assertEquals(day1, first.get("items").get(0).get("id").asText());
    JsonNode second = analyst.get(runs + "&order=attention&cursor=" + first.get("nextCursor").asText()).json();
    assertEquals(day2, second.get("items").get(0).get("id").asText());
    assertTrue(second.get("items").get(0).get("openingSuperseded").asBoolean());
    assertFalse(second.has("nextCursor"));

    accepted(analyst.submit(key(), imported(dir)));
    JsonNode all = analyst.get("/v1/books/" + bookId + "/runs?order=attention").json().get("items");
    assertEquals(day1, all.get(2).get("id").asText(), "a corrected blocked run needs nobody any more");
    JsonNode current = analyst.get("/v1/books/" + bookId + "/runs?current=true").json().get("items");
    assertEquals(2, current.size(), "the corrected run is left out");
    assertEquals(1, analyst.get("/v1/books/" + bookId + "/runs?to=2025-01-03&current=true").json()
        .get("items").size());
    assertEquals(1, analyst.get("/v1/books/" + bookId + "/runs?from=2025-01-04").json().get("items").size());
    assertEquals(0, analyst.get("/v1/books/" + bookId + "/runs?submittedBy=olga").json().get("items").size());
  }

  /** Development sign-in accepts anyone, so other machines must not reach it by default. */
  @Test
  void listensOnThisMachineOnly() throws Exception {
    for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
      for (InetAddress address : Collections.list(network.getInetAddresses())) {
        if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
          assertThrows(IOException.class, () -> {
            try (Socket socket = new Socket()) {
              socket.connect(new InetSocketAddress(address, server.port()), 1000);
            }
          }, address.getHostAddress());
        }
      }
    }
    Map<String, String> settings = new HashMap<>(environment);
    settings.putAll(Map.of("ATLAS_OIDC_ISSUER", "http://localhost/atlas", "ATLAS_OIDC_CLIENT_ID", "atlas",
        "ATLAS_OIDC_CLIENT_SECRET", "development only", "ATLAS_LISTEN", "0.0.0.0"));
    assertThrows(InvalidInputException.class, () -> Server.start(settings));
  }

  @Test
  void booksThatNeedSomeoneComeFirst() throws Exception {
    atlas("register", ORGANISATION, "A quiet book");
    atlas("grant", ORGANISATION, "A quiet book", "ana", "ANALYST");
    assertEquals("A quiet book", analyst.get("/v1/books").json().get("items").get(0).get("name").asText());
    finished(accepted(analyst.submit(key(), imported(EXAMPLES.resolve("batches-cash-break")))));
    JsonNode first = analyst.get("/v1/books").json().get("items").get(0);
    assertEquals(BOOK, first.get("name").asText());
    assertEquals(1, first.get("status").get("attention").asInt());
    assertEquals("2025-01-03", first.get("status").get("latestSession").asText());
    assertFalse(first.get("status").has("lastReadySession"), "a blocked close is not a successful session");

    grant("pia", "PORTFOLIO_MANAGER");
    Session manager = new Session("pia");
    assertFalse(manager.get("/v1/books").json().get("items").get(0).has("status"));
    assertEquals(0, manager.get("/v1/books/" + bookId + "/waiting").json().get("imports").size());
  }

  @Test
  void importsWaitUntilSomeoneCalculatesThem() throws Exception {
    ObjectNode body = imported(dir);
    String waiting = "/v1/books/" + bookId + "/waiting";
    String manifest = "/v1/books/" + bookId + "/manifests/" + body.get("manifestId").asText();
    JsonNode item = analyst.get(waiting).json().get("imports").get(0);
    assertEquals(body.get("manifestId"), item.get("manifestId"));
    assertEquals("2025-01-03", item.get("closingDate").asText());
    assertEquals(body.get("knowledgeCutoff"), item.get("knowledgeCutoff"));
    assertEquals("olga", item.get("importedBy").asText());
    assertFalse(analyst.get(manifest).json().has("runId"));

    String run = accepted(analyst.submit(key(), body));
    assertEquals(0, analyst.get(waiting).json().get("imports").size());
    assertEquals(run, analyst.get(manifest).json().get("runId").asText());
    replace("prices-closing.csv", "243.36", "243.40");
    accepted(analyst.submit(key(), imported(dir)));
    assertTrue(analyst.get(manifest).json().get("runSuperseded").asBoolean());
    assertEquals(404, new Session("sam").get(manifest).status());

    // Nothing closes on 7 January, but this run opens from it.
    assertEquals(0, analyst.get(waiting).json().get("missingSessions").size());
    sql("insert into run (organisation_id, id, book_id, opening_session, closing_session, revision, input_digest, "
        + "canonical_input, manifest_sha256, knowledge_cutoff, build_version, submitted_by) select organisation_id, "
        + "gen_random_uuid(), book_id, '2025-01-07', '2025-01-08', 1, 'x', 'x', manifest_sha256, knowledge_cutoff, "
        + "'x', 'x' from run where revision = 1");
    assertEquals("[\"2025-01-07\"]", analyst.get(waiting).json().get("missingSessions").toString());
  }

  @Test
  void aPreviewShowsEveryRowAndErrorAndStoresNothing() throws Exception {
    JsonNode good = operations.preview(dir).json();
    assertTrue(good.get("accepted").asBoolean(), good.toString());
    assertEquals("America/New_York", good.get("timeZone").asText());
    JsonNode bad = operations.preview(EXAMPLES.resolve("batches-rejected")).json();
    assertFalse(bad.get("accepted").asBoolean());
    assertEquals(2, bad.get("problems").size());
    int rejected = 0;
    for (JsonNode batch : bad.get("batches")) {
      assertEquals(batch.get("rowsRead").asInt(),
          batch.get("rowsAccepted").asInt() + batch.get("rowsRejected").asInt());
      rejected += batch.get("rowsRejected").asInt();
      for (JsonNode row : batch.get("rows")) {
        assertEquals(batch.get("columns").size(), row.get("values").size());
      }
    }
    assertEquals(2, rejected);
    assertEquals(REGISTERED, count("source_file"));
    assertEquals(0, count("manifest"));
    assertEquals(403, analyst.preview(dir).status());
    assertEquals(404, new Session("sam").preview(dir).status());
  }

  @Test
  void anInvalidRunHasAReportButNoFigures() throws Exception {
    replace("activity.csv", ",10,242,1,", ",-101,242,1,");
    String run = accepted(analyst.submit(key(), imported(dir)));
    JsonNode summary = finished(run);
    assertEquals("INVALID", summary.get("data").asText());
    assertFalse(summary.has("closingValue"));
    assertTrue(summary.has("reason"));
    assertEquals("NO_FIGURES", analyst.get(runPath(run) + "/holdings").code());
    assertEquals(200, analyst.get(runPath(run) + "/report").status());
  }

  @Test
  void responsesMatchTheGeneratedOpenApiDocument() throws Exception {
    JsonNode api = analyst.get("/v3/api-docs").json();
    Set<String> paths = new TreeSet<>();
    api.get("paths").fieldNames().forEachRemaining(paths::add);
    String run = "/v1/books/{bookId}/runs/{runId}";
    assertEquals(new TreeSet<>(Set.of("/v1/me", "/v1/books", "/v1/books/{bookId}/manifests",
        "/v1/books/{bookId}/manifests/preview", "/v1/books/{bookId}/manifests/{manifestId}",
        "/v1/books/{bookId}/instruments", "/v1/books/{bookId}/instruments/{instrumentId}",
        "/v1/books/{bookId}/instruments/{instrumentId}/{version}/confirmations",
        "/v1/books/{bookId}/rates", "/v1/books/{bookId}/mappings", "/v1/books/{bookId}/mappings/tests", "/v1/books/{bookId}/mappings/{name}/{version}",
        "/v1/books/{bookId}/mappings/{name}/{version}/activations",
        "/v1/books/{bookId}/waiting", "/v1/books/{bookId}/workspaces", "/v1/books/{bookId}/workspaces/{session}",
        "/v1/books/{bookId}/workspaces/{session}/files", "/v1/books/{bookId}/workspaces/{session}/files/{fileId}",
        "/v1/books/{bookId}/workspaces/{session}/files/{fileId}/reading", run + "/source-row",
        "/v1/books/{bookId}/workspaces/{session}/checks", "/v1/books/{bookId}/workspaces/{session}/confirmations",
        "/v1/books/{bookId}/runs", run, run + "/report", run + "/holdings", run + "/exceptions", run + "/drivers",
        run + "/inputs", run + "/history", run + "/reviews", run + "/publications",
        run + "/publications/{publicationId}", run + "/publications/{publicationId}/report.json",
        run + "/publications/{publicationId}/report.html", "/v1/books/{bookId}/publications",
        run + "/bridge", run + "/bridge/lines", run + "/cash", run + "/cash/steps", run + "/risk", run + "/changes",
        run + "/instruments/{instrumentId}", run + "/scenarios", run + "/scenarios/{scenarioId}",
        run + "/exceptions/{exceptionId}", run + "/exceptions/{exceptionId}/comments",
        run + "/exceptions/{exceptionId}/assignments")), paths);

    // The browser's client is generated from this file, so a change to the API has to be made there on purpose.
    Path approved = Path.of("..", "frontend", "api", "openapi.json");
    Path actual = Path.of("target", "openapi.json");
    JSON.writerWithDefaultPrettyPrinter().writeValue(actual.toFile(), api);
    assertEquals(JSON.readTree(approved.toFile()), api, "Review and copy backend/" + actual + " to frontend/api");

    ObjectNode body = imported(dir);
    String id = accepted(analyst.submit(key(), body));
    finished(id);
    String scenario = analyst.send(runPath(id) + "/scenarios", key(), null,
        Map.of("equityShock", "0", "usdInGbpShock", "0")).json().get("id").asText();
    assertEquals(201, analyst.send(runPath(id) + "/exceptions/x1/comments", key(), null, Map.of("text", "Seen"))
        .status());
    String publication = publish(id);
    JsonNode preview = api.get("components").get("schemas").get("PreviewView");
    JsonNode error = api.get("components").get("schemas").get("ErrorView");
    conforms(api, error, operations.upload(key(), EXAMPLES.resolve("batches-rejected")).json(), "error");
    conforms(api, error, new Session().get("/v1/books").json(), "error");
    conforms(api, preview, operations.preview(EXAMPLES.resolve("batches-rejected")).json(), "preview");
    String session = "/v1/books/" + bookId + "/workspaces/2025-01-03";
    Reply added = operations.send(operations.mutation(session + "/files", key())
        .header("Content-Type", "multipart/form-data; boundary=x").POST(BodyPublishers.ofString(
            "--x\r\nContent-Disposition: form-data; name=\"file\"; filename=\"activity.csv\"\r\n\r\n"
                + Files.readString(dir.resolve("activity.csv")) + "\r\n--x--\r\n")));
    assertEquals(201, added.status());
    atlas("register-source", ORGANISATION, EXAMPLES.resolve("sources/custodian.json").toString(), "Ada");
    atlas("register-mapping", ORGANISATION, EXAMPLES.resolve("layouts/comma/control-cash.mapping.json").toString(), "Ada");
    assertEquals(0, atlas("activate-mapping", ORGANISATION, "comma-control-cash", "1", "Invented", "Ben").exit());
    String mapped = operations.send(operations.mutation(session + "/files", key())
        .header("Content-Type", "multipart/form-data; boundary=x").POST(BodyPublishers.ofString(
            "--x\r\nContent-Disposition: form-data; name=\"file\"; filename=\"cash.csv\"\r\n\r\n"
                + Files.readString(EXAMPLES.resolve("layouts/comma/control-cash.csv")) + "\r\n--x--\r\n")))
        .json().get("fileId").asText();
    Reply proposed = operations.send("/v1/books/" + bookId + "/instruments", key(), null, Map.of("instrumentId", AAPL,
        "name", "Apple", "assetClass", "EQUITY", "issuer", "Apple Inc.",
        "listings", List.of(Map.of("venue", "XNAS", "currency", "USD", "priceUnit", "USD", "primary", true)),
        "identifiers", List.of(Map.of("scheme", "ISIN", "value", AAPL, "validFrom", "2000-01-01"))));
    assertEquals(201, proposed.status());
    for (String path : paths) {
      JsonNode get = api.get("paths").get(path).get("get");
      if (get == null || path.contains("/report")) {
        continue;
      }
      JsonNode schema = get.get("responses").get("200").get("content").elements().next().get("schema");
      Session who = path.contains("/workspaces") || path.contains("/mappings") || path.startsWith("/v1/books/{bookId}/instruments") ? operations : analyst; // Collecting files is for Operations.
      Reply reply = who.get(path.replace("{bookId}", bookId).replace("{runId}", id).replace("{session}", "2025-01-03")
          .replace("{manifestId}", body.get("manifestId").asText()).replace("{instrumentId}", AAPL)
          .replace("{exceptionId}", "x1").replace("{scenarioId}", scenario).replace("{publicationId}", publication)
          .replace("{fileId}", mapped).replace("{name}", "comma-control-cash").replace("{version}", "1")
          + (path.endsWith("/source-row") ? "?file=activity.csv&row=1" : path.endsWith("/changes") ? "?since=" + id : path.endsWith("/lines") ? "?driver=MARKET" : ""));
      assertEquals(200, reply.status(), path);
      conforms(api, schema, reply.json(), path);
    }
  }

  /** The D2 demonstration, part one: a dollar short, followed to the rows on both sides. */
  @Test
  void aCashDiscrepancyIsTracedToItsRows() throws Exception {
    replace("control-cash.csv", "8579.00", "8578.00");
    String run = calculated(dir);
    JsonNode found = analyst.get(runPath(run)).json();
    assertEquals("BLOCKED", found.get("data").asText());
    assertEquals("PROVISIONAL", found.get("risk").asText());
    assertEquals("CASH", found.get("exceptions").get(0).get("kind").asText());

    JsonNode cash = analyst.get(runPath(run) + "/cash").json();
    assertEquals("10000.00", cash.get("opening").get("amount").asText());
    List<String> balances = new ArrayList<>();
    List<JsonNode> steps = pages(analyst, runPath(run) + "/cash/steps", 1);
    steps.forEach(s -> balances.add(s.get("eventId").asText() + " " + s.get("balance").asText()));
    assertEquals(List.of("flow-1 11000.00", "fill-1 8579.00"), balances);
    assertEquals("8579.00", cash.get("expected").asText());
    assertEquals("8578.00", cash.get("reported").get("amount").asText());
    assertEquals("1.00", cash.get("difference").asText());
    assertTrue(sourceLine(steps.get(1).get("source")).startsWith("fill-1,"));
    assertTrue(sourceLine(cash.get("reported").get("source")).contains("8578.00"));
    assertTrue(sourceLine(cash.get("opening").get("source")).contains("10000.00"));
    // The limit is still broken, and still said to be.
    assertEquals(1, analyst.get(runPath(run) + "/risk").json().get("breaches").size());
  }

  private List<JsonNode> lines(String run, String driver) throws Exception {
    return pages(analyst, runPath(run) + "/bridge/lines?driver=" + driver, 1);
  }

  /** Whoever reads only the first page sees what mattered most, and the last page is really the last. */
  @Test
  void longListsArePagedLargestFirstAndCashInTheOrderApplied() throws Exception {
    List<String> flows = new ArrayList<>();
    for (int i = 1; i <= 120; i++) {
      String amount = (i % 2 == 0 ? "-" : "") + i;
      append("activity.csv", "many-%03d,2025-01-03T11:00:00-05:00,%d,FLOW,,,,,%s".formatted(i, i + 2, amount));
      flows.addFirst(amount);
    }
    replace("control-cash.csv", "8579.00", "8519.00"); // The new flows add up to -60.
    String run = calculated(dir);
    assertEquals("READY_FOR_REVIEW", analyst.get(runPath(run)).json().get("data").asText());

    flows.addFirst("1000");
    String path = runPath(run) + "/bridge/lines?driver=FLOWS";
    assertEquals(50, analyst.get(path).json().get("items").size());
    List<BigDecimal> shown = pages(analyst, path, 50).stream().map(l -> new BigDecimal(l.get("usd").asText())).toList();
    assertEquals(flows, shown.stream().map(a -> a.stripTrailingZeros().toPlainString()).toList());

    List<JsonNode> steps = pages(analyst, runPath(run) + "/cash/steps", 50);
    assertEquals(122, steps.size());
    BigDecimal balance = new BigDecimal(analyst.get(runPath(run) + "/cash").json().get("opening").get("amount").asText());
    for (JsonNode s : steps) {
      balance = balance.add(new BigDecimal(s.get("effect").asText()));
      assertEquals(0, balance.compareTo(new BigDecimal(s.get("balance").asText())), s.toString());
    }
    assertEquals(0, balance.compareTo(new BigDecimal("8519.00")));

    for (String bad : List.of("/bridge/lines?driver=TAX", "/bridge/lines", "/bridge/lines?driver=FEES&limit=101",
        "/cash/steps?limit=0", "/cash/steps?cursor=-1")) {
      assertEquals(400, analyst.get(runPath(run) + bad).status(), bad);
    }
  }

  @Test
  void theBridgeAddsUpAndPointsAtItsRows() throws Exception {
    String run = calculated(dir);
    JsonNode bridge = analyst.get(runPath(run) + "/bridge").json();
    JsonNode reported = analyst.get(runPath(run) + "/drivers").json();
    BigDecimal sum = new BigDecimal(bridge.get("roundingGbp").asText());
    for (JsonNode d : bridge.get("drivers")) {
      assertEquals(reported.get(d.get("name").asText().toLowerCase(Locale.ROOT)), d.get("gbp"));
      sum = sum.add(new BigDecimal(d.get("gbp").asText()));
      List<JsonNode> lines = lines(run, d.get("name").asText());
      if (d.has("usd")) {
        assertEquals(0, new BigDecimal(d.get("usd").asText()).compareTo(lines.stream()
            .map(l -> new BigDecimal(l.get("usd").asText())).reduce(BigDecimal.ZERO, BigDecimal::add)));
      }
      for (JsonNode line : lines) {
        assertFalse(line.get("sources").isEmpty());
        for (JsonNode source : line.get("sources")) {
          sourceLine(source);
        }
      }
    }
    assertEquals(bridge.get("pnlGbp").asText(), sum.toPlainString());
    JsonNode market = bridge.get("drivers").get(0);
    assertEquals("-49.00", market.get("usd").asText());
    assertEquals("100 × (243.36 − 243.85)", lines(run, "MARKET").getFirst().get("calculation").asText());
    assertEquals(3, lines(run, "MARKET").getFirst().get("sources").size());
    assertEquals("13.60", bridge.get("drivers").get(1).get("usd").asText());
    assertEquals("-1", bridge.get("drivers").get(3).get("usd").asText());
    assertEquals(4, lines(run, "CURRENCY").getFirst().get("sources").size());
    assertEquals(bridge.get("netFlowUsd").asText(), lines(run, "FLOWS").getFirst().get("usd").asText());
    assertEquals("America/New_York", bridge.get("timeZone").asText());
  }

  @Test
  void aHoldingIsTracedFromOpeningUnitsToTheStatement() throws Exception {
    replace("control-positions.csv", ",110", ",109");
    append("instruments.csv", "US0000000001,TWO,XNAS,USD,USD,2020-01-01,");
    append("control-positions.csv", "2025-01-03,US0000000001,5");
    append("prices-opening.csv",
        "US0000000001,2025-01-02,2025-01-02T16:00:00-05:00,2025-01-02T18:00:00-05:00,USD,2,px-1");
    append("prices-closing.csv",
        "US0000000001,2025-01-03,2025-01-03T16:00:00-05:00,2025-01-03T18:00:00-05:00,USD,3,px-2");
    String run = calculated(dir);
    JsonNode t = analyst.get(runPath(run) + "/instruments/" + AAPL).json();
    assertEquals("AAPL", t.get("symbol").asText());
    assertEquals("100", t.get("opening").get("amount").asText());
    assertEquals("110", t.get("steps").get(0).get("unitsAfter").asText());
    assertEquals("110", t.get("expected").asText());
    assertEquals("109", t.get("reported").get("amount").asText());
    assertEquals("1", t.get("difference").asText());
    assertEquals("2025-01-03T16:00:00-05:00", t.get("closingPrice").get("observedAt").asText());
    assertTrue(sourceLine(t.get("closingPrice").get("source")).contains("243.36"));

    assertEquals(4, t.get("rates").size());
    for (JsonNode rate : t.get("rates")) {
      assertTrue(sourceLine(rate.get("source")).contains(
          rate.get("observedAt").asText() + "," + rate.get("availableAt").asText() + ",EUR,"
              + rate.get("currency").asText() + "," + rate.get("perEuro").asText()));
    }

    // Only the statement knows this one. Absence is not zero, so there is no expected figure or difference.
    JsonNode stranger = analyst.get(runPath(run) + "/instruments/US0000000001").json();
    assertEquals("5", stranger.get("reported").get("amount").asText());
    assertFalse(stranger.has("expected"));
    assertFalse(stranger.has("difference"));
    assertEquals(404, analyst.get(runPath(run) + "/instruments/US0000000002").status());
  }

  @Test
  void holdingsAreSortedAndPagedByTheServer() throws Exception {
    append("instruments.csv", "US0000000001,TWO,XNAS,USD,USD,2020-01-01,");
    append("opening-positions.csv", "2025-01-02,US0000000001,9");
    append("control-positions.csv", "2025-01-03,US0000000001,9");
    append("prices-opening.csv",
        "US0000000001,2025-01-02,2025-01-02T16:00:00-05:00,2025-01-02T18:00:00-05:00,USD,2,px-1");
    append("prices-closing.csv",
        "US0000000001,2025-01-03,2025-01-03T16:00:00-05:00,2025-01-03T18:00:00-05:00,USD,3,px-2");
    String path = runPath(calculated(dir)) + "/holdings";
    JsonNode first = analyst.get(path + "?limit=1").json();
    assertEquals(AAPL, first.get("items").get(0).get("instrumentId").asText());
    assertTrue(first.get("items").get(0).get("overLimit").asBoolean());
    JsonNode second = analyst.get(path + "?limit=1&cursor=" + first.get("nextCursor").asText()).json();
    assertEquals("US0000000001", second.get("items").get(0).get("instrumentId").asText());
    assertFalse(second.has("nextCursor"));
    // 9 before 110: as numbers and not as text.
    assertEquals("9", analyst.get(path + "?sort=units&descending=false").json().get("items").get(0).get("units").asText());
    assertEquals(400, analyst.get(path + "?sort=colour").status());
  }

  /** The D2 demonstration, part two. */
  @Test
  void aScenarioIsStoredBesideTheRunAndNeverChangesIt() throws Exception {
    String run = calculated(dir);
    byte[] before = analyst.get(runPath(run) + "/report").body();
    String path = runPath(run) + "/scenarios";
    Map<String, String> shocks = Map.of("equityShock", "-0.20", "usdInGbpShock", "-0.05");
    String key = key();
    Reply made = analyst.send(path, key, null, shocks);
    assertEquals(201, made.status(), () -> new String(made.body(), StandardCharsets.UTF_8));
    JsonNode s = made.json();
    assertEquals("28485.16", s.get("baselineGbp").asText());
    assertEquals("22962.24", s.get("stressedGbp").asText());
    assertEquals("-5522.92", s.get("changeGbp").asText());
    assertEquals(run, s.get("runId").asText());
    assertEquals(s, analyst.get(path + "/" + s.get("id").asText()).json());
    assertEquals(s, analyst.send(path, key, null, shocks).json(), "a retry finds the same scenario");
    assertEquals(1, count("scenario"));
    assertEquals(409, analyst.send(path, key, null, Map.of("equityShock", "0", "usdInGbpShock", "0")).status());

    Reply total = analyst.send(path, key(), null, Map.of("equityShock", "-1", "usdInGbpShock", "0"));
    assertEquals(201, total.status());
    assertEquals("6913.26", total.json().get("stressedGbp").asText()); // 8,579 of cash at 0.82993 / 1.0299
    for (Map<String, String> bad : List.of(Map.of("equityShock", "0", "usdInGbpShock", "-1"),
        Map.of("equityShock", "-1.01", "usdInGbpShock", "0"), Map.of("equityShock", "1e2", "usdInGbpShock", "0"),
        Map.of("equityShock", "0"))) {
      assertEquals(422, analyst.send(path, key(), null, bad).status(), bad.toString());
    }
    grant("rita", "REVIEWER");
    assertEquals(403, new Session("rita").send(path, key(), null, shocks).status());
    assertEquals(403, operations.send(path, key(), null, shocks).status());
    assertEquals(2, count("scenario"));
    assertArrayEquals(before, analyst.get(runPath(run) + "/report").body());
    assertThrows(SQLException.class, () -> sql("delete from scenario"));
  }

  @Test
  void anExceptionKeepsEverythingSaidAboutIt() throws Exception {
    replace("control-cash.csv", "8579.00", "8578.00");
    String run = calculated(dir);
    String path = runPath(run) + "/exceptions/x1";
    Reply start = analyst.get(path);
    String version = start.raw().headers().firstValue("ETag").orElseThrow();
    assertEquals(version, start.json().get("version").asText());
    assertEquals(List.of("ana", "olga"), JSON.convertValue(start.json().get("assignees"), List.class));

    assertEquals(201, analyst.send(path + "/assignments", key(), version, Map.of("assignee", "olga")).status());
    assertEquals(412, analyst.send(path + "/assignments", key(), version, Map.of("assignee", "ana")).status());
    assertEquals(428, analyst.send(path + "/assignments", key(), null, Map.of("assignee", "ana")).status());
    assertEquals(400, analyst.send(path + "/assignments", key(), "*", Map.of("assignee", "ana")).status());
    JsonNode listed = analyst.get(runPath(run) + "/exceptions").json().get("items").get(0);
    assertEquals("olga", listed.get("assignee").asText());
    assertEquals("1.00", listed.get("difference").asText());
    String key = key();
    Map<String, String> text = Map.of("text", "Asked the custodian.\n<b>Not markup</b>");
    assertEquals(201, analyst.send(path + "/comments", key, null, text).status());
    assertEquals(201, analyst.send(path + "/comments", key, null, text).status());
    String now = analyst.get(path).json().get("version").asText();
    assertEquals(422, analyst.send(path + "/assignments", key(), now, Map.of("assignee", "nobody")).status());
    assertEquals(201, analyst.send(path + "/assignments", key(), now, Map.of()).status());

    JsonNode all = analyst.get(path).json();
    assertFalse(all.has("assignee"));
    assertFalse(analyst.get(runPath(run)).json().get("exceptions").get(0).has("assignee"));
    List<String> kinds = new ArrayList<>();
    all.get("notes").forEach(n -> kinds.add(n.get("kind").asText()));
    assertEquals(List.of("ASSIGNMENT", "COMMENT", "ASSIGNMENT"), kinds);
    assertEquals("olga", all.get("notes").get(0).get("assignee").asText());
    assertEquals(text.get("text"), all.get("notes").get(1).get("text").asText());

    assertEquals(400, analyst.send(path + "/comments", key(), null, Map.of("text", " ")).status());
    assertEquals(403, operations.send(path + "/comments", key(), null, text).status());
    for (String missing : List.of("x0", "x9", "x01", "nonsense")) {
      String other = runPath(run) + "/exceptions/" + missing;
      assertEquals(404, analyst.get(other).status(), missing);
      assertEquals(404, analyst.send(other + "/comments", key(), null, text).status(), missing);
    }
    // Talking about it does not resolve it.
    assertEquals("BLOCKED", analyst.get(runPath(run)).json().get("data").asText());
    assertThrows(
        SQLException.class, () -> sql("update investigation_event set body = 'x'"));
  }

  /** Two people act on what they both saw. The second has to look again. */
  @Test
  void racingAssignmentsKeepOne() throws Exception {
    replace("control-cash.csv", "8579.00", "8578.00");
    String path = runPath(calculated(dir)) + "/exceptions/x1/assignments";
    List<Integer> statuses = new ArrayList<>();
    for (Reply r : together(List.<Callable<Reply>>of(
        () -> analyst.send(path, key(), "\"0\"", Map.of("assignee", "ana")),
        () -> analyst.send(path, key(), "\"0\"", Map.of("assignee", "olga"))))) {
      statuses.add(r.status());
    }
    statuses.sort(null);
    assertEquals(List.of(201, 412), statuses);
    assertEquals(1, count("investigation_event"));
  }

  /** The D2 demonstration, part three. */
  @Test
  void twoRevisionsShowWhatChangedAndWhy() throws Exception {
    replace("control-cash.csv", "8579.00", "8578.00");
    String first = calculated(dir);
    String later = calculated(nextDay);
    replace("control-cash.csv", "8578.00", "8579.00");
    replace("prices-closing.csv", "243.36", "243.40");
    editPolicy(p -> p.put("version", "2").put("max_weight", "0.80"));
    assertEquals(0, atlas("register-policy", ORGANISATION, BOOK, dir.resolve("policy.json").toString()).exit());
    String reason = "The custodian’s first statement was wrong";
    assertEquals(400, operations.post("/manifests", key(), dir, "\u0007").status());
    assertEquals(201, operations.post("/manifests", key(), dir, reason).status());
    String second = calculated(dir);
    JsonNode changes = analyst.get(runPath(second) + "/changes?since=" + first).json();
    List<String> cells = new ArrayList<>();
    for (JsonNode c : changes.get("inputs")) {
      cells.add(c.get("role").asText() + " " + c.get("key").asText() + " " + c.get("column").asText() + " "
          + c.get("before").asText() + " > " + c.get("after").asText());
    }
    assertEquals(List.of("CONTROL_CASH USD amount 8578.00 > 8579.00",
        "PRICES " + AAPL + " raw_close 243.36 > 243.40"), cells.stream().sorted().toList());
    List<String> policy = new ArrayList<>();
    changes.get("policy").forEach(f -> policy.add(f.get("name").asText() + " " + f.get("after").asText()));
    assertEquals(List.of("version 2", "max_weight 0.80"), policy);
    Map<String, JsonNode> outputs = new HashMap<>();
    changes.get("outputs").forEach(f -> outputs.put(f.get("name").asText(), f));
    assertEquals("BLOCKED", outputs.get("status").get("before").asText());
    assertEquals("READY_FOR_REVIEW", outputs.get("status").get("after").asText());
    assertEquals("28485.16", outputs.get("closing_gbp").get("before").asText());
    assertEquals("olga", changes.get("afterImport").get("importedBy").asText());
    assertEquals(reason, changes.get("afterImport").get("reason").asText());

    // A row that only one side has is shown against nothing, never against zero.
    append("activity.csv", "flow-2,2025-01-03T11:00:00-05:00,3,FLOW,,,,,5");
    JsonNode added = analyst.get(runPath(calculated(dir)) + "/changes?since=" + second).json().get("inputs");
    assertEquals(9, added.size());
    for (JsonNode c : added) {
      assertEquals("flow-2", c.get("key").asText());
      assertFalse(c.has("before") || c.has("beforeSource"));
      assertTrue(sourceLine(c.get("afterSource")).startsWith("flow-2,"));
    }

    assertEquals(422, analyst.get(runPath(second) + "/changes?since=" + later).status());
    assertEquals(404, analyst.get(runPath(second) + "/changes?since=" + UUID.randomUUID()).status());
  }

  /** A portfolio manager sees only published reports, and there are none yet. */
  @Test
  void theNewRoutesKeepTheBoundary() throws Exception {
    String run = calculated(dir);
    grant("mo", "PORTFOLIO_MANAGER");
    for (Session outsider : List.of(new Session("mo"), new Session("stranger"))) {
      for (String part : List.of("/bridge", "/bridge/lines?driver=MARKET", "/cash", "/cash/steps", "/risk", "/holdings", "/instruments/" + AAPL,
          "/exceptions/x1", "/changes?since=" + run, "/scenarios/" + UUID.randomUUID())) {
        assertEquals(404, outsider.get(runPath(run) + part).status(), part);
      }
    }
  }

  @Test
  void figuresThatCannotBeReproducedAreNotExplained() throws Exception {
    String run = calculated(dir);
    sql("alter table run_result disable trigger all");
    sql("update run_result set report = replace(report, '\"build_version\" : \"', '\"build_version\" : \"older ')");
    assertEquals(200, analyst.get(runPath(run) + "/bridge").status());
    sql("update run_result set report = replace(report, '28485.16', '28485.17')");
    Reply refused = analyst.get(runPath(run) + "/bridge");
    assertEquals(409, refused.status());
    assertEquals("NOT_REPRODUCIBLE", refused.code());
  }

  /** The figures people saw stay readable. Explaining them with other rules would be a different answer. */
  @Test
  void aRunOfAnUnknownMethodIsReadButNotExplained() throws Exception {
    String run = calculated(dir);
    assertEquals(1, analyst.get(runPath(run)).json().get("method").asInt());
    sql("alter table run disable trigger all");
    sql("update run set method = 9");
    Reply read = analyst.get(runPath(run));
    assertEquals(200, read.status());
    assertEquals(9, read.json().get("method").asInt());
    assertEquals("28485.16", read.json().get("closingValue").asText());
    Reply refused = analyst.get(runPath(run) + "/bridge");
    assertEquals(409, refused.status());
    assertEquals("METHOD_UNSUPPORTED", refused.code());
  }

  /** Every field sent is documented with the right type. */
  private static void conforms(JsonNode api, JsonNode schema, JsonNode value, String at) {
    if (schema.has("$ref")) {
      String name = schema.get("$ref").asText().replace("#/components/schemas/", "");
      conforms(api, api.get("components").get("schemas").get(name), value, at);
      return;
    }
    switch (schema.path("type").asText()) {
      case "object" -> {
        assertTrue(value.isObject(), at);
        schema.path("required").forEach(f -> assertTrue(value.has(f.asText()), at + " lacks " + f.asText()));
        value.properties().forEach(f -> {
          assertTrue(schema.path("properties").has(f.getKey()), at + " has undocumented " + f.getKey());
          conforms(api, schema.get("properties").get(f.getKey()), f.getValue(), at + "." + f.getKey());
        });
      }
      case "array" -> value.forEach(v -> conforms(api, schema.get("items"), v, at + "[]"));
      case "string" -> assertTrue(value.isTextual(), at);
      case "integer" -> assertTrue(value.isIntegralNumber(), at);
      case "boolean" -> assertTrue(value.isBoolean(), at);
      default -> throw new AssertionError(at + ": " + schema);
    }
  }

  /** With one holding, a row of the wrong file or the wrong row could look right. */
  @Test
  void everyHoldingIsTracedToItsOwnRowWhateverTheOrder() throws Exception {
    String positions = "";
    String opening = "";
    String closing = "";
    String instruments = "";
    List<String> ids = List.of("ZED", "MID", "ABC");
    for (int i = 0; i < ids.size(); i++) {
      String id = ids.get(i);
      positions += "%s,%d\n".formatted(id, i + 1);
      instruments += id + "," + id + ",XNAS,USD,USD,2020-01-01,\n";
      String day = ",2025-01-02,2025-01-02T16:00:00-05:00,2025-01-02T18:00:00-05:00,USD,";
      opening += id + day + (10 + i) + ",px-1\n";
      closing = id + day.replace("01-02", "01-03") + (20 + i) + ",px-2\n" + closing; // The other way round.
    }
    append("instruments.csv", instruments.strip());
    append("opening-positions.csv", positions.strip().replaceAll("(?m)^", "2025-01-02,"));
    append("control-positions.csv", positions.strip().replaceAll("(?m)^", "2025-01-03,"));
    append("prices-opening.csv", opening.strip());
    append("prices-closing.csv", closing.strip());
    String run = calculated(dir);

    for (int i = 0; i < ids.size(); i++) {
      JsonNode trace = analyst.get(runPath(run) + "/instruments/" + ids.get(i)).json();
      for (String quote : List.of("openingPrice", "closingPrice")) {
        String price = String.valueOf((quote.equals("openingPrice") ? 10 : 20) + i);
        assertEquals(price, trace.get(quote).get("price").asText());
        String line = sourceLine(trace.get(quote).get("source"));
        assertTrue(line.startsWith(ids.get(i) + ",") && line.contains(",USD," + price + ","), line);
      }
    }
    int market = 0;
    for (JsonNode line : lines(run, "MARKET")) {
      for (JsonNode source : line.get("sources")) {
        assertTrue(sourceLine(source).contains(line.get("label").asText() + ","), line.toString());
        market++;
      }
    }
    assertEquals(4 * 3, market, "a position and two prices for each holding");

    List<String> reported = new ArrayList<>();
    analyst.get(runPath(run) + "/report").json().get("holdings").fieldNames().forEachRemaining(reported::add);
    assertEquals(4, reported.size());
    try (Connection c = asOwner(); Statement s = c.createStatement();
        ResultSet r = s.executeQuery("select string_agg(instrument_id, ',' order by report_position) from holding_result")) {
      r.next();
      assertEquals(String.join(",", reported), r.getString(1), "stored in the order of the report");
    }
  }
}
