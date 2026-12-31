package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.http.Server;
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
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

abstract class ApiTestBase extends DatabaseTestBase {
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

  static int identityPort() {
    return IDENTITY.getMappedPort(8080);
  }

  Server server;
  int port;
  String bookId;
  Session operations;
  Session analyst;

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
    port = start(settings);
    operations = new Session("olga");
    analyst = new Session("ana");
    bookId = analyst.get("/v1/books").json().get("items").get(0).get("id").asText();
  }

  int start(Map<String, String> settings) throws Exception {
    server = Server.start(settings);
    return server.port();
  }

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.close();
    }
  }

  void grant(String subject, String role) throws IOException {
    assertEquals(0, atlas("grant", ORGANISATION, BOOK, subject, role).exit());
  }

  record Reply(int status, JsonNode json, byte[] body, HttpResponse<byte[]> raw) {
    String code() {
      return json.get("code").asText();
    }
  }

  /** One person's browser: its own cookies, signed in through the provider's login page. */
  final class Session {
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
      assertEquals("/", done.uri().getPath(), "signing in leads to the app");
      assertEquals(subject, get("/v1/me").json().get("subject").asText());
    }

    HttpRequest.Builder request(String path) {
      return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    Reply send(HttpRequest.Builder request) throws IOException, InterruptedException {
      HttpResponse<byte[]> r = http.send(request.build(), BodyHandlers.ofByteArray());
      boolean isJson = r.headers().firstValue("Content-Type").orElse("").contains("json");
      return new Reply(r.statusCode(), isJson ? JSON.readTree(r.body()) : null, r.body(), r);
    }

    Reply get(String path) throws IOException, InterruptedException {
      return send(request(path));
    }

    HttpRequest.Builder mutation(String path, String key) {
      HttpRequest.Builder r = request(path);
      cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN"))
          .map(HttpCookie::getValue).findFirst().ifPresent(token -> r.header("X-XSRF-TOKEN", token));
      return key == null ? r : r.header("Idempotency-Key", key);
    }

    Reply send(String path, String key, String version, Object body) throws Exception {
      HttpRequest.Builder r = mutation(path, key).header("Content-Type", "application/json");
      if (version != null) {
        r.header("If-Match", version);
      }
      return send(r.POST(BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))));
    }

    Reply submit(String key, ObjectNode body) throws IOException, InterruptedException {
      return send(mutation("/v1/books/" + bookId + "/runs", key).header("Content-Type", "application/json")
          .POST(BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))));
    }

    Reply upload(String key, Path folder) throws IOException, InterruptedException {
      return post("/manifests", key, folder);
    }

    Reply preview(Path folder) throws IOException, InterruptedException {
      return post("/manifests/preview", key(), folder);
    }

    Reply post(String path, String key, Path folder) throws IOException, InterruptedException {
      return post(path, key, folder, null);
    }

    Reply post(String path, String key, Path folder, String reason) throws IOException, InterruptedException {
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
      if (reason != null) {
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"reason\"\r\n\r\n" + reason
            + "\r\n").getBytes(StandardCharsets.UTF_8));
      }
      body.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
      return send(mutation("/v1/books/" + bookId + path, key)
          .header("Content-Type", "multipart/form-data; boundary=" + boundary)
          .POST(BodyPublishers.ofByteArray(body.toByteArray())));
    }
  }

  static String key() {
    return UUID.randomUUID().toString();
  }

  long bookRevision() throws Exception {
    return analyst.get("/v1/books").json().get("items").get(0).get("revision").asLong();
  }

  /** Imports a folder and returns the request that would run it. */
  ObjectNode imported(Path folder) throws Exception {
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

  String accepted(Reply r) {
    assertEquals(202, r.status(), () -> new String(r.body(), StandardCharsets.UTF_8));
    return r.json().get("id").asText();
  }

  JsonNode finished(String run) throws Exception {
    for (int i = 0; i < 100; i++) {
      JsonNode json = analyst.get(runPath(run)).json();
      if (!Set.of("QUEUED", "RUNNING").contains(json.get("job").asText())) {
        return json;
      }
      Thread.sleep(100);
    }
    throw new AssertionError("The run did not finish");
  }

  String runPath(String run) {
    return "/v1/books/" + bookId + "/runs/" + run;
  }

  static <T> List<T> together(List<Callable<T>> work) throws Exception {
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

  String calculated(Path folder) throws Exception {
    String run = accepted(analyst.submit(key(), imported(folder)));
    finished(run);
    return run;
  }

  /** Every item of a paged list, in order, read a few at a time. */
  static List<JsonNode> pages(Session who, String path, int limit) throws Exception {
    List<JsonNode> items = new ArrayList<>();
    String start = path + (path.contains("?") ? "&" : "?") + "limit=" + limit;
    for (String next = start; next != null;) {
      Reply page = who.get(next);
      assertEquals(200, page.status(), next);
      assertTrue(page.json().get("items").size() <= limit);
      page.json().get("items").forEach(items::add);
      JsonNode cursor = page.json().get("nextCursor");
      next = cursor == null ? null : start + "&cursor=" + cursor.asText();
    }
    return items;
  }

  /** The line a source points at, so that a wrong file, row or line cannot pass. */
  String sourceLine(JsonNode source) throws IOException {
    List<String> lines = Files.readAllLines(dir.resolve(source.get("file").asText()));
    assertEquals(source.get("row").asInt() + 1, source.get("line").asInt());
    return lines.get(source.get("line").asInt() - 1);
  }

  /** The current ETag of a run's reviews, as one person sees it. */
  static String version(Session who, String path) throws Exception {
    return who.get(path + "/reviews").raw().headers().firstValue("ETag").orElseThrow();
  }

  static Reply decide(Session who, String path, String version, String action, List<String> breaches, String comment)
      throws Exception {
    ObjectNode body = JSON.createObjectNode().put("action", action);
    if (comment != null) {
      body.put("comment", comment);
    }
    breaches.forEach(body.putArray("acknowledgedBreachIds")::add);
    return who.send(path + "/reviews", key(), version, body);
  }

  static List<String> reasons(Session who, String path, String action) throws Exception {
    List<String> codes = new ArrayList<>();
    for (JsonNode d : who.get(path + "/reviews").json().get("decisions")) {
      if (d.get("action").asText().equals(action)) {
        d.get("reasons").forEach(r -> codes.add(r.get("code").asText()));
        assertEquals(codes.isEmpty(), d.get("allowed").asBoolean());
      }
    }
    return codes;
  }

  static void refused(int status, String code, Reply reply) {
    assertEquals(status + " " + code, reply.status() + " " + (reply.status() < 400 ? "accepted" : reply.code()));
  }

  /** Takes a run all the way, acknowledging any breach, and returns the publication ID. */
  String publish(String run) throws Exception {
    grant("rita", "REVIEWER");
    Session rita = new Session("rita");
    String path = runPath(run);
    List<String> breaches = new ArrayList<>();
    for (JsonNode e : analyst.get(path).json().get("exceptions")) {
      if (e.get("kind").asText().equals("WEIGHT")) {
        breaches.add(e.get("id").asText());
      }
    }
    assertEquals(201, decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), null).status());
    assertEquals(201, decide(rita, path, version(rita, path), "APPROVE", breaches, "Escalated").status());
    Reply done = rita.send(path + "/publications", key(), version(rita, path), Map.of());
    assertEquals(201, done.status(), () -> new String(done.body(), StandardCharsets.UTF_8));
    return done.json().get("id").asText();
  }
}
