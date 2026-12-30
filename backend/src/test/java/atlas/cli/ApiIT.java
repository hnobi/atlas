package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.http.Server;
import atlas.adapters.http.Sessions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/** C2. The HTTP contract over real connections, with real sign-in through a development identity provider. */
class ApiIT extends DatabaseTestBase {
  @SuppressWarnings("resource")
  private static final GenericContainer<?> IDENTITY = new GenericContainer<>(DockerImageName.parse(
      "ghcr.io/navikt/mock-oauth2-server:8.1.1"
          + "@sha256:36b58904552c07891e57abd710b8e8423c227b89510744107f10369dcebdaee5"))
      .withEnv("JSON_CONFIG", "{\"interactiveLogin\":true}")
      .withExposedPorts(8080)
      .waitingFor(Wait.forHttp("/atlas/.well-known/openid-configuration"));

  static {
    IDENTITY.start();
  }

  private Server server;
  private String bookId;
  private Session operations;
  private Session analyst;

  @BeforeEach
  void startServer() throws Exception {
    Map<String, String> settings = new HashMap<>(environment);
    settings.put("ATLAS_PORT", "0");
    settings.put("ATLAS_OIDC_ISSUER",
        "http://" + IDENTITY.getHost() + ":" + IDENTITY.getMappedPort(8080) + "/atlas");
    settings.put("ATLAS_OIDC_CLIENT_ID", "atlas");
    settings.put("ATLAS_OIDC_CLIENT_SECRET", "development only");
    grant("olga", "OPERATIONS");
    grant("ana", "ANALYST");
    server = Server.start(settings);
    operations = new Session("olga");
    analyst = new Session("ana");
    bookId = analyst.get("/v1/books").json().get("items").get(0).get("id").asText();
  }

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.close();
    }
  }

  private void grant(String subject, String role) throws IOException {
    assertEquals(0, atlas("grant", ORGANISATION, BOOK, subject, role).exit());
  }

  private record Reply(int status, JsonNode json, byte[] body, HttpResponse<byte[]> raw) {
    String code() {
      return json.get("code").asText();
    }
  }

  /** One person's browser: its own cookies, signed in through the provider's login page. */
  private final class Session {
    private final CookieManager cookies = new CookieManager();
    private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies)
        .followRedirects(HttpClient.Redirect.NORMAL).build();

    Session() {}

    Session(String subject) throws Exception {
      HttpResponse<byte[]> login = http.send(request("/oauth2/authorization/atlas").build(), BodyHandlers.ofByteArray());
      assertTrue(login.uri().toString().contains("/atlas/authorize"), login.uri().toString());
      HttpResponse<byte[]> done = http.send(HttpRequest.newBuilder(login.uri())
          .header("Content-Type", "application/x-www-form-urlencoded")
          .POST(BodyPublishers.ofString("username=" + URLEncoder.encode(subject, StandardCharsets.UTF_8)))
          .build(), BodyHandlers.ofByteArray());
      assertEquals(200, done.statusCode());
      assertEquals(subject, JSON.readTree(done.body()).get("subject").asText());
    }

    private HttpRequest.Builder request(String path) {
      return HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path));
    }

    private Reply send(HttpRequest.Builder request) throws IOException, InterruptedException {
      HttpResponse<byte[]> r = http.send(request.build(), BodyHandlers.ofByteArray());
      boolean isJson = r.headers().firstValue("Content-Type").orElse("").contains("json");
      return new Reply(r.statusCode(), isJson ? JSON.readTree(r.body()) : null, r.body(), r);
    }

    Reply get(String path) throws IOException, InterruptedException {
      return send(request(path));
    }

    private HttpRequest.Builder mutation(String path, String key) {
      HttpRequest.Builder r = request(path);
      cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN"))
          .map(HttpCookie::getValue).findFirst().ifPresent(token -> r.header("X-XSRF-TOKEN", token));
      return key == null ? r : r.header("Idempotency-Key", key);
    }

    Reply submit(String key, ObjectNode body) throws IOException, InterruptedException {
      return send(mutation("/v1/books/" + bookId + "/runs", key).header("Content-Type", "application/json")
          .POST(BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))));
    }

    Reply upload(String key, Path folder) throws IOException, InterruptedException {
      String boundary = "atlas-" + UUID.randomUUID();
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      try (Stream<Path> files = Files.list(folder)) {
        for (Path file : files.sorted().toList()) {
          String name = file.getFileName().toString();
          body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\""
              + (name.equals("manifest.json") ? "manifest" : "files") + "\"; filename=\"" + name
              + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
          body.writeBytes(Files.readAllBytes(file));
          body.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
        }
      }
      body.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
      return send(mutation("/v1/books/" + bookId + "/manifests", key)
          .header("Content-Type", "multipart/form-data; boundary=" + boundary)
          .POST(BodyPublishers.ofByteArray(body.toByteArray())));
    }
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }

  private long bookRevision() throws Exception {
    return analyst.get("/v1/books").json().get("items").get(0).get("revision").asLong();
  }

  /** Imports a folder and returns the request that would run it. */
  private ObjectNode imported(Path folder) throws Exception {
    Reply r = operations.upload(key(), folder);
    assertEquals(201, r.status(), () -> new String(r.body(), StandardCharsets.UTF_8));
    JsonNode manifest = JSON.readTree(folder.resolve("manifest.json").toFile());
    return JSON.createObjectNode()
        .put("manifestId", r.json().get("manifestId").asText())
        .put("openingDate", manifest.get("opening_session").asText())
        .put("closingDate", manifest.get("closing_session").asText())
        .put("knowledgeCutoff", manifest.get("knowledge_cutoff").asText())
        .put("bookRevision", bookRevision());
  }

  private String accepted(Reply r) {
    assertEquals(202, r.status(), () -> new String(r.body(), StandardCharsets.UTF_8));
    return r.json().get("id").asText();
  }

  private JsonNode finished(String run) throws Exception {
    for (int i = 0; i < 100; i++) {
      JsonNode json = analyst.get(runPath(run)).json();
      if (!Set.of("QUEUED", "RUNNING").contains(json.get("job").asText())) {
        return json;
      }
      Thread.sleep(100);
    }
    throw new AssertionError("The run did not finish");
  }

  private String runPath(String run) {
    return "/v1/books/" + bookId + "/runs/" + run;
  }

  private static <T> List<T> together(List<Callable<T>> work) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newFixedThreadPool(work.size())) {
      List<Future<T>> futures = new ArrayList<>();
      for (Callable<T> w : work) {
        futures.add(pool.submit(() -> {
          start.await();
          return w.call();
        }));
      }
      start.countDown();
      List<T> results = new ArrayList<>();
      for (Future<T> f : futures) {
        results.add(f.get());
      }
      return results;
    }
  }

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
    assertEquals(0, count("source_file"));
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
    for (String bad : List.of("limit=0", "limit=101", "limit=x", "cursor=x", "cursor=2025-01-03_x", "risk=x")) {
      assertEquals(400, analyst.get(runs + "?" + bad).status(), bad);
    }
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
        "/v1/books/{bookId}/runs", run, run + "/report", run + "/holdings", run + "/exceptions", run + "/drivers",
        run + "/inputs", run + "/history")), paths);

    String id = accepted(analyst.submit(key(), imported(dir)));
    finished(id);
    for (String path : paths) {
      JsonNode get = api.get("paths").get(path).get("get");
      if (get == null || path.endsWith("/report")) {
        continue;
      }
      JsonNode schema = get.get("responses").get("200").get("content").elements().next().get("schema");
      conforms(api, schema, analyst.get(path.replace("{bookId}", bookId).replace("{runId}", id)).json(), path);
    }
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
}
