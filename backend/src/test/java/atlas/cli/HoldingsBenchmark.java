package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Times one book of 100, 1,000 and 10,000 holdings, and the largest that the row limit allows, against the packaged
 * jar in its own process. Not part of the build: README.md has the command. It fails only if a figure is wrong,
 * because how fast is fast enough has to be agreed with the pilot team.
 */
class HoldingsBenchmark extends ApiTestBase {
  private static final Path OUT = Path.of("target", "benchmark");
  private static final String HEAP = System.getProperty("benchmark.heap", "1g");
  private static final int CORRECTIONS = 10;
  private static final int READS = 200;
  private static final int WARM_UP = 10;
  /** A slow read is repeated for this long only, but at least MIN_READS times. */
  private static final long READ_NANOS = 8_000_000_000L;
  private static final int MIN_READS = 3;
  private static final int READERS = 4;
  private static final BigDecimal USD_PER_EUR = new BigDecimal("1.0299");
  private static final BigDecimal GBP_PER_EUR = new BigDecimal("0.82993");

  private final ArrayNode steps = JSON.createArrayNode();
  private Process process;
  private Path collections;
  private long peakRssKb;

  /** The server as people run it, so that its memory and CPU are not mixed with those of this client. */
  @Override
  int start(Map<String, String> settings) throws Exception {
    Files.createDirectories(OUT);
    collections = Files.createTempFile(made, "gc", ".log");
    sql("alter database " + environment.get("ATLAS_DB_URL").replaceAll(".*/|[?].*", "")
        + " set session_preload_libraries = 'auto_explain'"); // Loaded, but silent until the plans are wanted.
    int free;
    try (ServerSocket socket = new ServerSocket(0)) {
      free = socket.getLocalPort();
    }
    ProcessBuilder java = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-Xmx" + HEAP, "-Xlog:gc:file=" + collections, "-jar", Path.of("target", "atlas.jar").toString(), "serve");
    java.environment().putAll(settings);
    java.environment().put("ATLAS_PORT", String.valueOf(free));
    process = java.redirectErrorStream(true).redirectOutput(OUT.resolve("server.log").toFile()).start();
    port = free;
    for (int i = 0; i < 300 && process.isAlive(); i++) {
      try {
        if (new Session().get("/v1/me").status() == 401) {
          return free;
        }
      } catch (IOException e) {
        Thread.sleep(100); // Not listening yet.
      }
    }
    throw new AssertionError("The server did not start. See " + OUT.resolve("server.log"));
  }

  @AfterEach
  void stopProcess() throws InterruptedException {
    if (process != null) {
      process.destroy();
      process.waitFor();
    }
  }

  static IntStream sizes() {
    return Arrays.stream(System.getProperty("benchmark.sizes", "100,1000,10000,16000").split(",")).mapToInt(Integer::parseInt);
  }

  @ParameterizedTest
  @MethodSource("sizes")
  void holdings(int size) throws Exception {
    Workload book = new Workload(size);
    int rows = book.write(0);
    List<Long> preview = new ArrayList<>();
    List<Long> importing = new ArrayList<>();
    List<Long> waiting = new ArrayList<>();
    List<Long> calculating = new ArrayList<>();
    String run = null;
    Usage before = usage();
    for (int i = 0; i <= CORRECTIONS; i++) {
      book.write(i); // A price corrected by a cent, so every round is a real correction.
      boolean counts = i > 0; // The first round also loads the classes.
      long t = System.nanoTime();
      assertEquals(200, operations.preview(dir).status());
      add(preview, t, counts);
      t = System.nanoTime();
      ObjectNode wanted = imported(dir);
      add(importing, t, counts);
      run = accepted(analyst.submit(key(), wanted));
      t = System.nanoTime();
      await(run, "RUNNING", "SUCCEEDED");
      add(waiting, t, counts);
      t = System.nanoTime();
      await(run, "SUCCEEDED");
      add(calculating, t, counts);
      peakRssKb = Math.max(peakRssKb, rssKb());
    }
    Usage after = usage();
    step("Preview", preview);
    step("Import", importing);
    step("Wait for the worker", waiting);
    step("Calculate and store", calculating);
    JsonNode done = analyst.get(runPath(run)).json();
    assertEquals("READY_FOR_REVIEW", done.get("data").asText());
    assertEquals(book.closingGbp().toPlainString(), done.get("closingValue").asText(), "worked out separately");

    String path = runPath(run);
    read("Book list", "/v1/books");
    read("Run", path);
    read("Bridge", path + "/bridge");
    read("Bridge rows, first page", path + "/bridge/lines?driver=MARKET");
    read("Holdings, first page", path + "/holdings");
    read("One holding", path + "/instruments/" + Workload.id(0));
    read("Risk", path + "/risk");
    read("Exceptions", path + "/exceptions");
    read("Changes since the revision before", path + "/changes?since=" + done.get("supersedes").asText());
    read("Stored report", path + "/report");
    together(path + "/bridge");
    long t = System.nanoTime();
    publish(run);
    step("Submit, approve and publish", List.of(System.nanoTime() - t));
    t = System.nanoTime();
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
    step("Verify " + (CORRECTIONS + 1) + " runs", List.of(System.nanoTime() - t));

    double corrections = CORRECTIONS + 1;
    ObjectNode report = JSON.createObjectNode().put("holdings", size).put("rows", rows).put("heap", HEAP)
        .put("bytes", book.bytes).put("reportBytes", analyst.get(path + "/report").body().length)
        .put("serverCpuMsPerCorrection", Math.round((after.serverSeconds - before.serverSeconds) * 1e3 / corrections))
        .put("databaseCpuMsPerCorrection", Math.round((after.databaseMicros - before.databaseMicros) / 1e3 / corrections))
        .put("largestSampledRssMb", Math.max(peakRssKb, rssKb()) / 1024);
    collections(report);
    report.set("steps", steps);
    report.set("plans", plans(size, path));
    Files.writeString(OUT.resolve(size + ".json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
    print(report);
  }

  private static void add(List<Long> times, long start, boolean counts) {
    if (counts) {
      times.add(System.nanoTime() - start);
    }
  }

  private void await(String run, String... states) throws Exception {
    try (Connection c = Database.from(environment).open(); var s = c.prepareStatement("select state from job where run_id = ?::uuid")) {
      s.setString(1, run);
      for (int i = 0; i < 30_000; i++) {
        try (ResultSet r = s.executeQuery()) {
          r.next();
          assertTrue(!r.getString(1).equals("FAILED"), "The calculation failed");
          if (Arrays.asList(states).contains(r.getString(1))) {
            return;
          }
        }
        Thread.sleep(5);
      }
    }
    throw new AssertionError("The run did not finish");
  }

  private void read(String name, String path) throws Exception {
    long begun = System.nanoTime();
    int bytes = 0;
    for (int i = 0; i == 0 || i < WARM_UP && System.nanoTime() - begun < READ_NANOS / 4; i++) {
      Reply r = analyst.get(path);
      assertEquals(200, r.status(), path);
      bytes = r.body().length;
    }
    step(name, reads(analyst, path)).put("kB", Math.round(bytes / 100.0) / 10.0);
  }

  private static List<Long> reads(Session who, String path) throws Exception {
    List<Long> times = new ArrayList<>();
    long begun = System.nanoTime();
    while (times.size() < READS && (times.size() < MIN_READS || System.nanoTime() - begun < READ_NANOS)) {
      long t = System.nanoTime();
      assertEquals(200, who.get(path).status(), path);
      times.add(System.nanoTime() - t);
    }
    return times;
  }

  private void together(String path) throws Exception {
    List<Callable<List<Long>>> readers = new ArrayList<>();
    for (int i = 0; i < READERS; i++) {
      Session own = new Session("ana");
      readers.add(() -> reads(own, path));
    }
    List<Long> all = new ArrayList<>();
    together(readers).forEach(all::addAll);
    step("Bridge, " + READERS + " people at once", all);
    peakRssKb = Math.max(peakRssKb, rssKb());
  }

  private ObjectNode step(String name, List<Long> nanos) {
    long[] sorted = nanos.stream().mapToLong(Long::longValue).sorted().toArray();
    ObjectNode s = steps.addObject().put("name", name).put("samples", sorted.length)
        .put("p50Ms", millis(at(sorted, 0.50))).put("maxMs", millis(sorted[sorted.length - 1]));
    if (sorted.length >= 20) {
      s.put("p95Ms", millis(at(sorted, 0.95)));
    }
    if (sorted.length >= 100) {
      s.put("p99Ms", millis(at(sorted, 0.99)));
    }
    return s;
  }

  /** The nearest rank, so it is always a time that was measured. */
  private static long at(long[] sorted, double share) {
    return sorted[(int) Math.ceil(share * sorted.length) - 1];
  }

  private static double millis(long nanos) {
    return Math.round(nanos / 1e5) / 10.0;
  }

  private record Usage(double serverSeconds, long databaseMicros) {}

  private Usage usage() throws Exception {
    String cpu = POSTGRES.execInContainer("cat", "/sys/fs/cgroup/cpu.stat").getStdout();
    return new Usage(cpuSeconds(),
        Long.parseLong(cpu.lines().findFirst().orElseThrow().replace("usage_usec ", "")));
  }

  /** From ps, because Java does not report the time of another process on macOS. */
  private double cpuSeconds() throws Exception {
    double seconds = 0;
    for (String part : ps("time").split("[:-]")) {
      seconds = seconds * 60 + Double.parseDouble(part);
    }
    return seconds;
  }

  private long rssKb() throws Exception {
    return Long.parseLong(ps("rss"));
  }

  private String ps(String column) throws Exception {
    Process ps = new ProcessBuilder("ps", "-o", column + "=", "-p", String.valueOf(process.pid())).start();
    return new String(ps.getInputStream().readAllBytes(), StandardCharsets.US_ASCII).trim();
  }

  /** The heap just before and just after each collection. What is left after one may still hold garbage, so it is an upper bound. */
  private void collections(ObjectNode report) throws IOException {
    Pattern pause = Pattern.compile("Pause .* ([0-9]+)M->([0-9]+)M\\([0-9]+M\\) ([0-9.]+)ms");
    long full = 0;
    long kept = 0;
    double longest = 0;
    for (String line : Files.readAllLines(collections)) {
      Matcher m = pause.matcher(line);
      if (m.find()) {
        full = Math.max(full, Long.parseLong(m.group(1)));
        kept = Math.max(kept, Long.parseLong(m.group(2)));
        longest = Math.max(longest, Double.parseDouble(m.group(3)));
      }
    }
    report.put("peakHeapMb", full).put("mostHeapAfterCollectionMb", kept).put("longestPauseMs", longest);
  }

  /** One more correction and one read of each page, with the database explaining every statement it runs. */
  private ArrayNode plans(int size, String path) throws Exception {
    String since = OffsetDateTime.now().toString();
    explain("0");
    try {
      Workload book = new Workload(size);
      book.write(CORRECTIONS + 1);
      await(accepted(analyst.submit(key(), imported(dir))), "SUCCEEDED");
      for (String page : List.of("/v1/books", path, path + "/bridge", path + "/reviews")) {
        assertEquals(200, analyst.get(page).status());
      }
    } finally {
      explain("-1");
    }
    Thread.sleep(500); // The container's log arrives a little later.
    String log = POSTGRES.getLogs();
    int from = log.lastIndexOf("BENCHMARK PLANS");
    log = log.substring(Math.max(from, 0));
    Files.writeString(OUT.resolve(size + "-plans.txt"), "Since " + since + "\n" + log);
    Matcher m = Pattern.compile("duration: ([0-9.]+) ms\\s+plan:\\s+Query Text: (.*?)(?=\\n\\S+ \\S+ \\S+ \\[|\\z)",
        Pattern.DOTALL).matcher(log);
    record Kind(String text, double[] sum) {}
    Map<String, Kind> kinds = new java.util.LinkedHashMap<>();
    while (m.find()) {
      String text = m.group(2).replaceAll("\\s+", " ").trim();
      if (text.startsWith("select state from job")) {
        continue; // This client, waiting.
      }
      Kind k = kinds.computeIfAbsent(text.substring(0, Math.min(60, text.length())),
          x -> new Kind(text, new double[2]));
      k.sum[0]++;
      k.sum[1] += Double.parseDouble(m.group(1));
    }
    ArrayNode found = JSON.createArrayNode();
    kinds.values().stream().sorted((a, b) -> Double.compare(b.sum[1], a.sum[1])).limit(6)
        .forEach(k -> found.addObject().put("totalMs", Math.round(k.sum[1] * 10) / 10.0).put("times", (int) k.sum[0])
            .put("statement", k.text.substring(0, Math.min(110, k.text.length()))));
    return found;
  }

  private void explain(String threshold) throws Exception {
    try (Connection c = Database.from(environment).open(); Statement s = c.createStatement()) {
      s.execute("load 'auto_explain'");
      if (threshold.equals("0")) {
        s.execute("do $$ begin raise log 'BENCHMARK PLANS'; end $$");
      }
      s.execute("alter system set auto_explain.log_analyze = on");
      s.execute("alter system set auto_explain.log_buffers = on");
      s.execute("alter system set auto_explain.log_min_duration = " + threshold);
      s.execute("select pg_reload_conf()");
    }
    Thread.sleep(300);
  }

  private static void print(ObjectNode r) throws IOException {
    StringBuilder b = new StringBuilder("\n## %,d holdings, %,d rows, %.1f MB of files, -Xmx%s\n\n".formatted(
        r.get("holdings").asInt(), r.get("rows").asInt(), r.get("bytes").asLong() / 1e6, HEAP));
    b.append("| Step | Samples | p50 ms | p95 ms | p99 ms | Slowest ms | Reply kB |\n|---|---|---|---|---|---|---|\n");
    for (JsonNode s : r.get("steps")) {
      b.append(String.format(Locale.ROOT, "| %s | %d | %s | %s | %s | %s | %s |%n", s.get("name").asText(),
          s.get("samples").asInt(), s.get("p50Ms"), s.path("p95Ms").asText("–"), s.path("p99Ms").asText("–"),
          s.get("maxMs"), s.path("kB").asText("–")));
    }
    for (String f : List.of("serverCpuMsPerCorrection", "databaseCpuMsPerCorrection", "peakHeapMb",
        "mostHeapAfterCollectionMb", "largestSampledRssMb", "longestPauseMs", "reportBytes")) {
      b.append("- ").append(f).append(": ").append(r.get(f)).append('\n');
    }
    r.get("plans").forEach(p -> b.append("- ").append(p.get("totalMs")).append(" ms in ").append(p.get("times"))
        .append(": ").append(p.get("statement").asText()).append('\n'));
    Files.writeString(OUT.resolve(r.get("holdings").asInt() + ".md"), b);
    System.out.println(b);
  }

  /** One trade for each holding and one flow. The seed is the size, so the same size always gives the same files. */
  private final class Workload {
    private final int size;
    private final Random random;
    private long bytes;
    private BigDecimal closingUsd;

    Workload(int size) {
      this.size = size;
      this.random = new Random(size);
    }

    static String id(int n) {
      return "US%010d".formatted(n);
    }

    private BigDecimal number(int low, int high, int places) {
      int scale = BigDecimal.TEN.pow(places).intValue();
      return BigDecimal.valueOf(random.nextInt(low * scale, high * scale), places);
    }

    BigDecimal closingGbp() {
      return closingUsd.multiply(GBP_PER_EUR.divide(USD_PER_EUR, MathContext.DECIMAL128)).setScale(2, RoundingMode.HALF_EVEN);
    }

    /** Returns the number of rows in all files. */
    int write(int correction) throws IOException {
      random.setSeed(size);
      StringBuilder instruments = new StringBuilder();
      StringBuilder opening = new StringBuilder();
      StringBuilder closing = new StringBuilder();
      StringBuilder first = new StringBuilder();
      StringBuilder last = new StringBuilder();
      StringBuilder activity = new StringBuilder("flow-1,2025-01-03T09:00:00-05:00,1,FLOW,,,,,1000\n");
      BigDecimal openingCash = BigDecimal.valueOf(10_000L * size);
      BigDecimal cash = openingCash.add(BigDecimal.valueOf(1000));
      closingUsd = BigDecimal.ZERO;
      for (int i = 0; i < size; i++) {
        String id = id(i);
        BigDecimal held = number(100, 1000, 0);
        BigDecimal before = number(5, 500, 2);
        BigDecimal after = before.add(number(-4, 4, 2)).add(i == 0 ? BigDecimal.valueOf(correction, 2) : BigDecimal.ZERO);
        BigDecimal units = number(1, 20, 3).multiply(BigDecimal.valueOf(random.nextBoolean() ? 1 : -1));
        BigDecimal price = before.add(number(-1, 1, 2));
        BigDecimal fee = number(0, 3, 2);
        cash = cash.subtract(units.multiply(price)).subtract(fee);
        closingUsd = closingUsd.add(held.add(units).multiply(after));
        instruments.append(id).append(",S").append(i).append(",XNAS,USD,USD,2020-01-01,\n");
        opening.append("2025-01-02,").append(id).append(',').append(held).append('\n');
        closing.append("2025-01-03,").append(id).append(',').append(held.add(units)).append('\n');
        first.append(id).append(",2025-01-02,2025-01-02T16:00:00-05:00,2025-01-02T18:00:00-05:00,USD,")
            .append(before).append(",px-1\n");
        last.append(id).append(",2025-01-03,2025-01-03T16:00:00-05:00,2025-01-03T18:00:00-05:00,USD,")
            .append(after).append(",px-2\n");
        String time = Instant.parse("2025-01-03T14:30:00Z").plusSeconds(i).toString();
        activity.append("fill-").append(i).append(',').append(time).append(',').append(i + 2).append(",TRADE,")
            .append(id).append(',').append(units).append(',').append(price).append(',').append(fee).append(",\n");
      }
      closingUsd = closingUsd.add(cash);
      supply("instruments.csv", instruments, size);
      supply("opening-positions.csv", opening, size);
      supply("control-positions.csv", closing, size);
      supply("prices-opening.csv", first, size);
      supply("prices-closing.csv", last, size);
      supply("activity.csv", activity, size + 1);
      supply("opening-cash.csv", "2025-01-02,USD," + openingCash + ",TRADE_DATE\n", 1);
      supply("control-cash.csv", "2025-01-03,USD," + cash.toPlainString() + ",TRADE_DATE\n", 1);
      editManifest(m -> m.put("knowledge_cutoff", Instant.parse("2025-01-04T08:00:00Z").plusSeconds(correction).toString()));
      bytes = 0;
      int rows = 0;
      for (JsonNode b : JSON.readTree(dir.resolve("manifest.json").toFile()).get("batches")) {
        bytes += Files.size(dir.resolve(b.get("file").asText()));
        rows += b.get("row_count").asInt();
      }
      return rows;
    }

    private void supply(String file, CharSequence rows, int count) throws IOException {
      String header = Files.readAllLines(dir.resolve(file)).getFirst();
      HoldingsBenchmark.this.supply(file, header + "\n" + rows, count);
    }
  }
}
