package atlas.adapters.sources;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Against a server of its own. Nothing here contacts the European Central Bank. */
class EcbSourceTest {
  private interface Handler {
    void answer(HttpExchange x) throws IOException;
  }

  private final CountDownLatch end = new CountDownLatch(1);
  private final List<HttpExchange> seen = new ArrayList<>();
  private HttpServer server;
  private volatile Handler handler;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.setExecutor(Executors.newCachedThreadPool());
    server.createContext("/", x -> {
      seen.add(x);
      handler.answer(x);
      x.close();
    });
    server.start();
  }

  @AfterEach
  void stop() {
    end.countDown();
    server.stop(0);
  }

  private RateSource.Answer fetch() throws Exception {
    return new EcbSource(URI.create("http://localhost:" + server.getAddress().getPort()), Duration.ofSeconds(1), 1000)
        .fetch(List.of("GBP", "USD"), LocalDate.parse("2025-01-02"), LocalDate.parse("2025-01-03"));
  }

  private static Handler replies(int status, String type, byte[] body) {
    return x -> {
      if (type != null) {
        x.getResponseHeaders().add("Content-Type", type);
      }
      x.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
      x.getResponseBody().write(body);
    };
  }

  private String refused() {
    return assertThrows(IOException.class, this::fetch).getMessage();
  }

  @Test
  void asksForTheSeriesAndTheDaysAndSendsNothingElse() throws Exception {
    handler = replies(200, "text/csv", "a,b\n".getBytes());
    RateSource.Answer answer = fetch();
    assertArrayEquals("a,b\n".getBytes(), answer.content());
    HttpExchange x = seen.getFirst();
    assertEquals("GET /service/data/EXR/D.GBP+USD.EUR.SP00.A?startPeriod=2025-01-02&endPeriod=2025-01-03&format=csvdata",
        x.getRequestMethod() + " " + x.getRequestURI());
    assertTrue(answer.address().endsWith(x.getRequestURI().toString()));
    Set<String> headers = new TreeSet<>(x.getRequestHeaders().keySet());
    headers.removeAll(Set.of("Connection", "Host", "Http2-settings", "Upgrade", "User-agent", "Content-length"));
    assertEquals(Set.of(), headers);
    assertTrue(x.getRequestHeaders().getFirst("User-agent").startsWith("Java-http-client/"));
  }

  @Test
  void anEmptyAnswerIsAnAnswer() throws Exception {
    handler = replies(200, "text/csv", new byte[0]);
    assertEquals(0, fetch().content().length);
  }

  @Test
  void anErrorOrAPageIsNot() {
    handler = replies(503, "text/csv", "busy".getBytes());
    assertEquals("Answered with status 503", refused());
    handler = replies(200, "text/html", "<p>Maintenance".getBytes());
    assertEquals("Answered with something other than CSV", refused());
    handler = replies(200, null, "a".getBytes());
    assertEquals("Answered with something other than CSV", refused());
  }

  @Test
  void aRedirectIsNotFollowed() {
    handler = x -> {
      x.getResponseHeaders().add("Location", "/elsewhere");
      x.sendResponseHeaders(302, -1);
    };
    assertEquals("Answered with status 302", refused());
    assertEquals(1, seen.size());
  }

  @Test
  void tooMuchIsNotTakenIn() throws Exception {
    handler = replies(200, "text/csv", new byte[1000]);
    assertEquals(1000, fetch().content().length);
    handler = replies(200, "text/csv", new byte[1001]);
    assertEquals("The answer is larger than 1000 bytes", refused());
  }

  @Test
  void anAnswerThatNeverEndsIsGivenUp() {
    handler = x -> {
      x.getResponseHeaders().add("Content-Type", "text/csv");
      x.sendResponseHeaders(200, 0);
      x.getResponseBody().write('a');
      x.getResponseBody().flush();
      try {
        end.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    };
    assertEquals("No complete answer within 1 seconds", refused());
  }

  @Test
  void noServerIsNoAnswer() {
    server.stop(0);
    assertEquals("No connection", refused());
  }

  /** The address is part of the program. Neither a setting nor a caller can name another. */
  @Test
  void nobodyElseCanChooseTheAddress() {
    assertEquals(1, EcbSource.class.getConstructors().length);
    assertEquals(0, EcbSource.class.getConstructors()[0].getParameterCount());
  }
}
