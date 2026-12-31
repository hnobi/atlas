package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.CookieManager;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The server as a hosting platform runs it: its own process, behind a proxy that ends HTTPS. */
class HostingIT extends ApiTestBase {
  private static final String PASSWORD = "for tests";

  @TempDir Path place;
  private final List<AutoCloseable> closing = new ArrayList<>();
  private Process process;
  private Path log;
  private SSLContext tls;
  private Path keys;

  @BeforeEach
  void makeACertificate() throws Exception {
    keys = place.resolve("keys.p12");
    assertEquals(0, new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
        "-genkeypair", "-alias", "test", "-keyalg", "EC", "-dname", "CN=atlas.test", "-validity", "2",
        "-ext", "san=dns:atlas.test,dns:login.test", "-storetype", "PKCS12", "-keystore", keys.toString(),
        "-storepass", PASSWORD).inheritIO().start().waitFor());
    KeyStore store = KeyStore.getInstance(keys.toFile(), PASSWORD.toCharArray());
    KeyManagerFactory own = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    own.init(store, PASSWORD.toCharArray());
    TrustManagerFactory trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trusted.init(store);
    tls = SSLContext.getInstance("TLS");
    tls.init(own.getKeyManagers(), trusted.getTrustManagers(), null);
  }

  @AfterEach
  void stopAll() throws Exception {
    if (process != null) {
      process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
    }
    for (AutoCloseable c : closing) {
      c.close();
    }
  }

  @Test
  void signInBehindAnHttpsProxyReturnsToHttps() throws Exception {
    Relay login = keep(Relay.https(tls, identityPort()));
    Relay atlas = keep(Relay.https(tls, launch(hosted(login))));
    CookieManager cookies = new CookieManager();
    HttpClient browser = keep(HttpClient.newBuilder().sslContext(tls).cookieHandler(cookies).build());

    // What a visitor claims about the host or port must not move the address that sign-in returns to.
    HttpResponse<String> begin = browser.send(to(atlas, "/oauth2/authorization/atlas")
        .header("X-Forwarded-Host", "evil.example").header("X-Forwarded-Port", "4444")
        .header("Forwarded", "host=evil.example").build(), BodyHandlers.ofString());
    assertEquals(302, begin.statusCode());
    String authorize = begin.headers().firstValue("Location").orElseThrow();
    assertTrue(authorize.startsWith("https://login.test:"), authorize);
    assertTrue(authorize.contains("redirect_uri=https://atlas.test/login/oauth2/code/atlas"), authorize);

    HttpResponse<String> named = browser.send(HttpRequest.newBuilder(URI.create(authorize))
        .header("Content-Type", "application/x-www-form-urlencoded").POST(BodyPublishers.ofString("username=ana"))
        .build(), BodyHandlers.ofString());
    URI back = URI.create(named.headers().firstValue("Location").orElseThrow());
    assertEquals("https://atlas.test", back.getScheme() + "://" + back.getHost());
    HttpResponse<String> done = browser.send(
        to(atlas, back.getRawPath() + "?" + back.getRawQuery()).build(), BodyHandlers.ofString());
    assertEquals(302, done.statusCode());
    assertEquals("/", URI.create(done.headers().firstValue("Location").orElseThrow()).getPath());

    HttpResponse<String> me = browser.send(to(atlas, "/v1/me").build(), BodyHandlers.ofString());
    assertEquals("ana", JSON.readTree(me.body()).get("subject").asText());
    assertEquals("max-age=31536000", me.headers().firstValue("Strict-Transport-Security").orElseThrow());
    assertTrue(cookies.getCookieStore().getCookies().stream().allMatch(c -> c.getSecure()), "cookies only over https");

    // Refused with a reason, and not by cutting the connection.
    String token = cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN"))
        .findFirst().orElseThrow().getValue();
    byte[] large = ("--b\r\nContent-Disposition: form-data; name=\"files\"; filename=\"a.csv\"\r\n\r\n"
        + "x".repeat(31 * 1024 * 1024) + "\r\n--b--\r\n").getBytes(StandardCharsets.US_ASCII);
    String cookie = cookies.getCookieStore().getCookies().stream().map(c -> c.getName() + "=" + c.getValue())
        .collect(Collectors.joining("; "));
    // Like many programs, this one sends everything before it reads the answer.
    try (Socket socket = tls.getSocketFactory().createSocket("atlas.test", atlas.port())) {
      OutputStream out = socket.getOutputStream();
      out.write(("POST /v1/books/" + bookId + "/manifests/preview HTTP/1.1\r\nHost: atlas.test\r\nCookie: " + cookie
          + "\r\nX-XSRF-TOKEN: " + token + "\r\nContent-Type: multipart/form-data; boundary=b\r\nContent-Length: "
          + large.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      out.write(large);
      out.flush();
      String answer = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      assertTrue(answer.startsWith("HTTP/1.1 413"), answer);
      assertTrue(answer.contains("One upload may have at most 30 MB, and one file in it 16 MB"), answer);
    }

    stopServer(); // Its worker could take the run instead.
    submit(dir);
    until(() -> Files.readString(log).contains("run="));
    assertJsonLines();
  }

  /** Commands run on the platform too, and so does all that is logged before the server is up. */
  @ParameterizedTest
  @ValueSource(strings = {"local", "test"})
  void aCommandLogsApartFromItsReport(String kind) throws Exception {
    assertEquals(0, atlas("schedule", ORGANISATION, BOOK, EXAMPLES.resolve("batches/calendar.json").toString(),
        "2025-01-03", "PT6H", place.toString()).exit());
    begin(Map.of("ATLAS_ENVIRONMENT", kind, "ATLAS_DB_URL", environment.get("ATLAS_DB_URL"),
        "ATLAS_DB_USER", environment.get("ATLAS_DB_USER"), "ATLAS_DB_PASSWORD", environment.get("ATLAS_DB_PASSWORD")),
        "check");
    assertTrue(process.waitFor(60, TimeUnit.SECONDS));
    String report = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertTrue(report.startsWith("{") && JSON.readTree(report).isObject(), report);
    assertTrue(read(log).contains("incident="), read(log));
    if (kind.equals("test")) {
      assertJsonLines();
    } else {
      assertTrue(read(log).startsWith("20"), "plain lines for people");
    }
  }

  private void assertJsonLines() throws IOException {
    for (String line : Files.readAllLines(log)) {
      assertTrue(line.startsWith("{"), line);
      JsonNode entry = JSON.readTree(line);
      for (String field : List.of("time", "severity", "logger", "message")) {
        assertTrue(entry.hasNonNull(field), line);
      }
      assertFalse(line.contains("ana"), "no names in the log");
    }
  }

  @Test
  void anOperationalServerRefusesTheSampleOrganisation() throws Exception {
    Relay login = keep(Relay.https(tls, identityPort()));
    Map<String, String> settings = hosted(login);
    settings.put("ATLAS_ENVIRONMENT", "operational");
    begin(settings);
    assertTrue(process.waitFor(60, TimeUnit.SECONDS));
    assertEquals(2, process.exitValue());
    assertTrue(new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
        .contains("This database holds the sample organisation, so it cannot be operational"));

    sql("update organisation set name = 'A firm'");
    launch(settings);
  }

  /** On this machine nobody stands in front of Atlas, so only a visitor could have written these. */
  @Test
  void aLocalServerIgnoresForwardedHeaders() throws Exception {
    HttpResponse<String> r = plain().send(HttpRequest.newBuilder(at(port, "/oauth2/authorization/atlas"))
        .header("X-Forwarded-Proto", "https").header("X-Forwarded-Host", "evil.example").build(),
        BodyHandlers.ofString());
    String target = r.headers().firstValue("Location").orElseThrow();
    assertTrue(target.contains("redirect_uri=http://localhost:" + port + "/login"), target);
    assertTrue(r.headers().firstValue("Strict-Transport-Security").isEmpty());
  }

  @Test
  void healthTellsAFailingDatabaseFromAFailingServer() throws Exception {
    stopServer();
    Relay network = keep(Relay.to(POSTGRES.getMappedPort(5432)));
    Map<String, String> settings = local();
    settings.put("ATLAS_DB_URL", settings.get("ATLAS_DB_URL").replace(
        ":" + POSTGRES.getMappedPort(5432) + "/", ":" + network.port() + "/"));
    int own = start(settings);
    assertHealth(own, 200, 200);
    HttpResponse<String> anyone = plain().send(HttpRequest.newBuilder(at(own, "/health/ready")).build(),
        BodyHandlers.ofString());
    assertEquals("{\"status\":\"UP\"}", anyone.body());

    for (Relay.Network broken : List.of(Relay.Network.REFUSING, Relay.Network.SILENT)) {
      network.become(broken);
      Thread.sleep(1100); // An answer is kept for one second.
      assertHealth(own, 200, 503);
      long start = System.nanoTime();
      together(Collections.nCopies(20, () -> {
        assertHealth(own, 200, 503);
        return null;
      }));
      assertTrue(System.nanoTime() - start < 2_000_000_000L, "many questions wait together, not one after another");
      network.become(Relay.Network.UP);
      until(() -> health(own, "ready") == 200);
    }
  }

  /** The platform kills what is left after ten seconds. */
  @Test
  void stoppingFinishesTheRunInHandAndTakesNoOther() throws Exception {
    stopServer();
    String first = submit(dir);
    String second = submit(nextDay);
    try (Connection blocker = asOwner(); Statement s = blocker.createStatement()) {
      blocker.setAutoCommit(false);
      s.execute("lock table run_result in access exclusive mode");
      launch(local());
      until("select count(*) from pg_locks where not granted and relation = 'run_result'::regclass");
      process.destroy(); // SIGTERM.
      Thread.sleep(1000);
      blocker.rollback();
    }
    assertTrue(process.waitFor(9, TimeUnit.SECONDS));
    assertEquals("SUCCEEDED", historyOf(first).get("job_state").asText());
    assertEquals("QUEUED", historyOf(second).get("job_state").asText(), "left for the next server");
  }

  @Test
  void aRunThatCannotFinishDoesNotHoldUpTheStop() throws Exception {
    stopServer();
    String run = submit(dir);
    try (Connection blocker = asOwner(); Statement s = blocker.createStatement()) {
      blocker.setAutoCommit(false);
      s.execute("lock table run_result in access exclusive mode");
      launch(local());
      until("select count(*) from pg_locks where not granted and relation = 'run_result'::regclass");
      long start = System.nanoTime();
      process.destroy();
      assertTrue(process.waitFor(9, TimeUnit.SECONDS), "stopped within the platform's ten seconds");
      assertTrue(System.nanoTime() - start > 1_000_000_000L, "it was given a chance to finish");
      blocker.rollback();
    }
    sql("update job set lease_until = now() - interval '1 second'"); // Stands in for waiting five minutes.
    assertEquals(run, atlas("work").json().get("completed").get(0).get("run_id").asText());
    assertEquals(1, count("run_result"));
  }

  /** The worker has started by then, and nobody would have told it to stop. */
  @Test
  void aStartThatFailsEnds() throws Exception {
    Map<String, String> settings = local();
    settings.put("ATLAS_PORT", String.valueOf(port)); // Taken by the server of this test.
    begin(settings);
    assertTrue(process.waitFor(20, TimeUnit.SECONDS), () -> read(log));
    assertEquals(3, process.exitValue());
  }

  /** One account for everything is allowed on this machine, but not without a word. */
  @Test
  void aLocalServerWarnsAboutAnAccountThatCouldChangeHistory() throws Exception {
    launch(local());
    assertFalse(read(log).contains("could change stored results"), read(log));
    process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
    Map<String, String> settings = local();
    settings.putAll(owner());
    launch(settings);
    assertTrue(read(log).contains("WARN  a.a.http.Server trace=- This database account could change stored results"),
        read(log));
  }

  // The server in its own process.

  private Map<String, String> local() {
    Map<String, String> settings = new HashMap<>(environment);
    settings.put("ATLAS_PORT", "0");
    settings.put("ATLAS_OIDC_ISSUER", "http://localhost:" + identityPort() + "/atlas");
    settings.put("ATLAS_OIDC_CLIENT_ID", "atlas");
    settings.put("ATLAS_OIDC_CLIENT_SECRET", "development only");
    return settings;
  }

  private Map<String, String> hosted(Relay login) {
    Map<String, String> settings = local();
    settings.remove("ATLAS_PORT");
    settings.put("PORT", "0");
    settings.put("ATLAS_ENVIRONMENT", "test");
    settings.put("ATLAS_OIDC_ISSUER", "https://login.test:" + login.port() + "/atlas");
    settings.put("ATLAS_OIDC_CLIENT_SECRET", "not-a-real-secret");
    return settings;
  }

  private void begin(Map<String, String> settings) throws IOException {
    begin(settings, "serve");
  }

  private void begin(Map<String, String> settings, String command) throws IOException {
    log = place.resolve("server-" + System.nanoTime() + ".log");
    ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-Djavax.net.ssl.trustStore=" + keys, "-Djavax.net.ssl.trustStorePassword=" + PASSWORD,
        "-cp", System.getProperty("java.class.path"), "atlas.cli.Main", command);
    builder.environment().keySet().removeIf(name -> name.startsWith("ATLAS_"));
    builder.environment().putAll(settings);
    process = builder.redirectError(log.toFile()).start();
  }

  /** Returns the port it listens on. */
  private int launch(Map<String, String> settings) throws Exception {
    begin(settings);
    InputStream out = process.getInputStream();
    StringBuilder text = new StringBuilder();
    for (int c = out.read(); c >= 0 && c != '}'; c = out.read()) {
      text.append((char) c);
    }
    assertTrue(text.toString().contains("LISTENING"), () -> text + read(log));
    return URI.create(JSON.readTree(text + "}").get("url").asText()).getPort();
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      return e.toString();
    }
  }

  private <T extends AutoCloseable> T keep(T resource) {
    closing.addFirst(resource);
    return resource;
  }

  private HttpClient plain() {
    return keep(HttpClient.newHttpClient());
  }

  private static URI at(int port, String path) {
    return URI.create("http://localhost:" + port + path);
  }

  private static HttpRequest.Builder to(Relay proxy, String path) {
    return HttpRequest.newBuilder(URI.create("https://atlas.test:" + proxy.port() + path));
  }

  private void assertHealth(int port, int live, int ready) throws Exception {
    assertEquals(live, health(port, "live"), "live");
    assertEquals(ready, health(port, "ready"), "ready");
  }

  private int health(int port, String kind) throws Exception {
    try (HttpClient client = HttpClient.newHttpClient()) {
      HttpResponse<String> r = client.send(HttpRequest.newBuilder(at(port, "/health/" + kind))
          .timeout(Duration.ofSeconds(5)).build(), BodyHandlers.ofString());
      assertNotNull(r.body());
      return r.statusCode();
    }
  }

  private void until(String countsAboveZero) throws Exception {
    until(() -> {
      try (Connection c = asOwner(); Statement s = c.createStatement();
          ResultSet r = s.executeQuery(countsAboveZero)) {
        r.next();
        return r.getLong(1) > 0;
      }
    });
  }

  private static void until(Callable<Boolean> done) throws Exception {
    for (int i = 0; i < 200; i++) {
      if (done.call()) {
        return;
      }
      Thread.sleep(100);
    }
    throw new AssertionError("Timed out");
  }
}
