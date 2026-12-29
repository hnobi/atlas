package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.ingestion.SourceFile;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A3. The command line from file to report and exit code. */
class MainTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path EXAMPLE = Path.of("..", "example");

  /** From shasum -a 256 example/book.json, not from Atlas. */
  private static final String EXAMPLE_SHA256 = "fd1c94adf6af2f57518bebc7551f6383a44d03813d9daeb3ca829319b95d3830";

  @TempDir Path dir;
  private ObjectNode book;

  private record Outcome(int exit, String text, String log) {
    JsonNode json() throws IOException {
      return JSON.readTree(text);
    }
  }

  @BeforeEach
  void loadExample() throws IOException {
    book = (ObjectNode) JSON.readTree(EXAMPLE.resolve("book.json").toFile());
  }

  private static Outcome run(String... args) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    int exit = Main.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Outcome(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  private Outcome runText(String text) throws IOException {
    return run(Files.writeString(dir.resolve("book.json"), text).toString());
  }

  private Outcome runWith(Consumer<ObjectNode> change) throws IOException {
    change.accept(book);
    return runText(JSON.writeValueAsString(book));
  }

  private static ObjectNode asset(ObjectNode b) {
    return (ObjectNode) b.get("assets").get(0);
  }

  private static ObjectNode event(ObjectNode b, int i) {
    return (ObjectNode) b.get("events").get(i);
  }

  private static void assertInvalid(Outcome r) throws IOException {
    assertEquals(2, r.exit(), r.text());
    assertEquals("INVALID", r.json().get("status").asText());
    assertEquals("UNAVAILABLE", r.json().get("risk_status").asText());
    assertFalse(r.json().get("reason").asText().isBlank());
    assertEquals(3, r.json().size(), "an invalid book must not show any figures");
  }

  /** Six agreed additions identify the run. Everything else must equal the reference report. */
  @Test
  void exampleMatchesTheReferenceReport() throws IOException {
    Outcome r = run(EXAMPLE.resolve("book.json").toString());
    ObjectNode actual = (ObjectNode) r.json();
    assertEquals("UNVERIFIED", actual.remove("external_valuation").asText());
    assertEquals("2025-01-02", actual.remove("start").asText());
    assertEquals("0.75", actual.remove("max_weight").asText());
    assertEquals(JSON.readTree("{\"equity\":\"-0.20\",\"usd\":\"-0.05\"}"), actual.remove("shocks"));
    assertEquals(EXAMPLE_SHA256, actual.remove("input_sha256").asText());
    assertTrue(actual.remove("build_version").asText().matches("[0-9]+\\.[0-9]+\\.[0-9]+(-SNAPSHOT)?"));
    assertEquals(JSON.readTree(EXAMPLE.resolve("report.json").toFile()), actual);
    assertEquals(0, r.exit());
  }

  @Test
  void sameFileGivesTheSameBytes() {
    String path = EXAMPLE.resolve("book.json").toString();
    Outcome first = run(path);
    assertEquals(first, run(path));
    assertEquals("input sha256=" + EXAMPLE_SHA256, first.log().strip());
  }

  @Test
  void reportShowsWhichDatesAndPolicyWereUsed() throws IOException {
    JsonNode r = runWith(b -> b.put("start", "2024-12-31").put("max_weight", "1").put("usd_shock", "0")).json();
    assertEquals("2024-12-31", r.get("start").asText());
    assertEquals("CLEAR", r.get("risk_status").asText());
    assertEquals("1", r.get("max_weight").asText());
    assertEquals("0", r.get("shocks").get("usd").asText());
  }

  @Test
  void aRejectedFileStillHasItsDigestLogged() throws IOException {
    Outcome r = runText("{");
    assertInvalid(r);
    // printf '{' | shasum -a 256
    assertEquals("input sha256=021fb596db81e6d02bf3d2586ee3981fe519f275c0ac9ca76bbcf2ebb4097d96", r.log().strip());
  }

  @Test
  void clearWhenTheLimitAllowsTheWeight() throws IOException {
    Outcome r = runWith(b -> b.put("max_weight", "0.80"));
    assertEquals(0, r.exit());
    assertEquals("CLEAR", r.json().get("risk_status").asText());
    assertTrue(r.json().get("exceptions").isEmpty());
  }

  @Test
  void oneShareShortBlocksAndTheBreachStaysVisible() throws IOException {
    Outcome r = runWith(b -> asset(b).put("reported_units", "109"));
    assertEquals(1, r.exit());
    assertEquals("BLOCKED", r.json().get("status").asText());
    assertEquals("PROVISIONAL", r.json().get("risk_status").asText());
    assertEquals(JSON.readTree("""
        [{"kind":"UNITS","id":"US0378331005","expected":"110","reported":"109"},
         {"kind":"WEIGHT","id":"US0378331005","limit_pct":"75.00","actual_pct":"75.73"}]"""),
        r.json().get("exceptions"));
  }

  @Test
  void cashDifferenceBlocks() throws IOException {
    Outcome r = runWith(b -> b.put("reported_cash", "8579.000000000001"));
    assertEquals(1, r.exit());
    assertEquals("CASH", r.json().get("exceptions").get(0).get("kind").asText());
  }

  @Test
  void anOverrideFieldCannotHideABreak() throws IOException {
    assertInvalid(runWith(b -> {
      asset(b).put("reported_units", "109");
      b.put("override", "approved");
    }));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "", " 243.36", "NaN", "Infinity", "1e2", "1,000", "1_000", ".5", "5.",
      "0x10", "١", "1234567890123456789", "1.1234567890123"})
  void refusesBadPrices(String price) throws IOException {
    assertInvalid(runWith(b -> asset(b).putArray("prices").add("243.85").add(price)));
  }

  @Test
  void refusesMissingPrices() throws IOException {
    assertInvalid(runWith(b -> asset(b).remove("prices")));
    assertInvalid(runWith(b -> asset(b).putArray("prices").add("243.85")));
    assertInvalid(runWith(b -> asset(b).putArray("prices").add("243.85").addNull()));
    assertInvalid(runWith(b -> asset(b).putArray("prices").add("1").add("2").add("3")));
    assertInvalid(runWith(b -> asset(b).put("prices", "24"))); // Python unpacks this as ["2", "4"].
  }

  @Test
  void refusesNumbersThatAreNotStrings() throws IOException {
    assertInvalid(runWith(b -> b.put("opening_cash", 10000)));
  }

  @Test
  void refusesBadEvents() throws IOException {
    assertInvalid(runWith(b -> event(b, 1).put("id", "flow-1")));
    loadExample();
    assertInvalid(runWith(b -> event(b, 1).put("units", "-101")));
    loadExample();
    assertInvalid(runWith(b -> event(b, 1).put("type", "SPLIT")));
    loadExample();
    assertInvalid(runWith(b -> event(b, 1).remove("fee")));
    loadExample();
    assertInvalid(runWith(b -> event(b, 0).put("fee", "1"))); // A fee on a flow would be dropped silently.
  }

  @Test
  void refusesBadDatesAndProvenance() throws IOException {
    for (String date : new String[] {"2025-01-03", "2025-02-30", "20250102", "02/01/2025"}) {
      assertInvalid(runWith(b -> b.put("start", date)));
    }
    loadExample();
    assertInvalid(runWith(b -> b.put("control_source", " ")));
    loadExample();
    assertInvalid(runWith(b -> b.remove("market_source")));
  }

  @Test
  void refusesDocumentsThatAreNotOneCleanJsonObject() throws IOException {
    assertInvalid(runText(""));
    assertInvalid(runText("[]"));
    assertInvalid(runText("{"));
    String good = JSON.writeValueAsString(book);
    assertInvalid(runText(good + "{}"));
    assertInvalid(runText("{\"reported_cash\":\"8579\"," + good.substring(1))); // duplicate key
    assertInvalid(run(Files.write(dir.resolve("latin1.json"), new byte[] {'"', (byte) 0xE9, '"'}).toString()));
  }

  @Test
  void refusesAMissingFileOrArgument() throws IOException {
    assertInvalid(run(dir.resolve("absent.json").toString()));
    assertInvalid(run());
    assertInvalid(run("a", "b"));
  }

  /** An ID that only looks different would split one holding in two and hide a limit breach. */
  @ParameterizedTest
  @ValueSource(strings = {"US0378331005 ", " US0378331005", "US0378331005\u00a0", "US03783\u200b31005",
      "US0378331005\n"})
  void refusesIdsWithHiddenOrMalformedCharacters(String id) throws IOException {
    assertInvalid(runWith(b -> {
      asset(b).put("id", id);
      event(b, 1).put("asset", id);
    }));
  }

  /** Such IDs all print as "?", so two holdings would share one JSON key. */
  @Test
  void refusesAnUnpairedSurrogateInAnId() throws IOException {
    assertInvalid(runText(JSON.writeValueAsString(book).replace("US0378331005", "\\ud800")));
  }

  @Test
  void refusesOneSymbolUnderTwoIds() throws IOException {
    Consumer<ObjectNode> split = b -> {
      asset(b).put("opening_units", "50").put("reported_units", "60");
      ObjectNode second = asset(b).deepCopy();
      second.put("id", "OTHER").put("opening_units", "50").put("reported_units", "50");
      ((ArrayNode) b.get("assets")).add(second);
    };
    assertInvalid(runWith(split));
    loadExample();
    // The same book with distinct symbols is accepted, so the symbol is what was refused.
    assertEquals(0, runWith(split.andThen(b -> ((ObjectNode) b.get("assets").get(1)).put("symbol", "MSFT"))).exit());
  }

  @Test
  void refusesAFileOneByteOverTheLimit() throws IOException {
    String text = JSON.writeValueAsString(book);
    String full = text + " ".repeat(SourceFile.MAX_BYTES - text.getBytes(StandardCharsets.UTF_8).length);
    assertEquals(0, runText(full).exit());
    assertInvalid(runText(full + " "));
  }

  /** Uncaught, an Error makes the JVM exit 1, which means BLOCKED. */
  @Test
  void anErrorIsNotReportedAsBlocked() {
    PrintStream failing = new PrintStream(OutputStream.nullOutputStream()) {
      @Override
      public void print(String text) {
        throw new StackOverflowError("simulated");
      }
    };
    int exit = Main.run(new String[] {EXAMPLE.resolve("book.json").toString()}, failing,
        new PrintStream(OutputStream.nullOutputStream()));
    assertEquals(3, exit);
  }

  /** Exit 0 must never be returned for a report nobody received. */
  @Test
  void aFailedWriteIsNotReportedAsReady() {
    PrintStream broken = new PrintStream(new OutputStream() {
      @Override
      public void write(int b) throws IOException {
        throw new IOException("disk full");
      }
    });
    int exit = Main.run(new String[] {EXAMPLE.resolve("book.json").toString()}, broken,
        new PrintStream(OutputStream.nullOutputStream()));
    assertEquals(3, exit);
  }
}
