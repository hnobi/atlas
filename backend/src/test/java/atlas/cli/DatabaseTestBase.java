package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import atlas.adapters.Database;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** A real PostgreSQL with a new database for each test, holding one registered book. */
abstract class DatabaseTestBase extends BatchSetTestBase {
  private static final String IMAGE =
      "postgres:17-alpine@sha256:84962f84a57fd2e6333de040999ad81cb6497e10bbf428579955fec06c5db325";
  static final String ORGANISATION = "Example organisation";
  static final String BOOK = "Training mandate";
  /** The files of the policy and calendar that every test registers. */
  static final int REGISTERED = 2;

  @SuppressWarnings("resource")
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(image());

  static DockerImageName image() {
    return DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres");
  }

  @TempDir Path nextDay;
  @TempDir Path made;
  Map<String, String> environment;

  static {
    POSTGRES.start(); // Shared by every test class. Testcontainers removes it when the JVM exits.
  }

  @BeforeEach
  void prepare() throws Exception {
    String name = "t" + UUID.randomUUID().toString().replace("-", "");
    try (Connection c = POSTGRES.createConnection(""); Statement s = c.createStatement()) {
      s.execute("create database " + name);
    }
    environment = Map.of(
        "ATLAS_DB_URL", POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + name),
        "ATLAS_DB_USER", "atlas_server",
        "ATLAS_DB_PASSWORD", "for tests");
    assertEquals(0, migrate().exit());
    try (Connection c = POSTGRES.createConnection(""); Statement s = c.createStatement()) {
      s.execute("do $$ begin create role atlas_server login password 'for tests' in role atlas_app; "
          + "exception when duplicate_object then null; end $$"); // Shared by every test class.
    }
    assertEquals(0, atlas("register", ORGANISATION, BOOK).exit());
    for (String kind : List.of("policy", "calendar")) {
      assertEquals(0, atlas("register-" + kind, ORGANISATION, BOOK,
          EXAMPLES.resolve("batches/" + kind + ".json").toString()).exit());
    }
    try (Stream<Path> files = Files.list(EXAMPLES.resolve("batches-next-day"))) {
      for (Path f : files.toList()) {
        Files.copy(f, nextDay.resolve(f.getFileName()));
      }
    }
  }

  /** The same database for the account that owns it. Atlas itself runs with the restricted one, as it should. */
  Map<String, String> owner() {
    Map<String, String> owner = new HashMap<>(environment);
    owner.put("ATLAS_DB_USER", POSTGRES.getUsername());
    owner.put("ATLAS_DB_PASSWORD", POSTGRES.getPassword());
    return owner;
  }

  Connection asOwner() throws SQLException {
    return Database.from(owner()).open();
  }

  Outcome migrate() throws IOException {
    return atlas(owner(), "migrate");
  }

  Outcome atlas(String... args) throws IOException {
    return atlas(environment, args);
  }

  Outcome atlas(Map<String, String> environment, String... args) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    int exit = Main.run(args, environment, new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
    String text = out.toString(StandardCharsets.UTF_8);
    assertNotEquals(3, exit, () -> err.toString(StandardCharsets.UTF_8));
    return new Outcome(exit, JSON.readTree(text), text);
  }

  /** Lets the book use method 2 for sessions that close on this date or later. */
  void useMethodTwo(String firstSession) throws IOException {
    Outcome r = atlas("use-method", ORGANISATION, BOOK, "2", firstSession);
    assertEquals(0, r.exit(), r.text());
  }

  JsonNode submitted(Path folder) throws IOException {
    Outcome r = atlas("submit", folder.resolve("manifest.json").toString());
    assertEquals(0, r.exit(), r.text());
    return r.json();
  }

  String submit(Path folder) throws IOException {
    return submitted(folder).get("run_id").asText();
  }

  JsonNode historyOf(String run) throws IOException {
    for (JsonNode r : atlas("history", ORGANISATION, BOOK).json().get("runs")) {
      if (r.get("run_id").asText().equals(run)) {
        return r;
      }
    }
    throw new AssertionError(run);
  }

  long count(String table) throws SQLException {
    try (Connection c = asOwner(); Statement s = c.createStatement();
        ResultSet r = s.executeQuery("select count(*) from " + table)) {
      r.next();
      return r.getLong(1);
    }
  }

  /** The first column of every row. */
  List<String> texts(String query) throws SQLException {
    List<String> found = new ArrayList<>();
    try (Connection c = asOwner(); Statement s = c.createStatement();
        ResultSet r = s.executeQuery(query)) {
      while (r.next()) {
        found.add(r.getString(1));
      }
    }
    return found;
  }

  void sql(String statement) throws SQLException {
    try (Connection c = asOwner(); Statement s = c.createStatement()) {
      s.execute(statement);
    }
  }

  /** A copy of a set with some text replaced in every file, in order, and the checksums made right again. */
  Path changed(Path set, String name, String... replacements) throws IOException {
    Path target = Files.createDirectory(made.resolve(name));
    ObjectNode manifest = null;
    try (Stream<Path> files = Files.list(set)) {
      for (Path f : files.toList()) {
        String text = Files.readString(f);
        for (int i = 0; i < replacements.length && !f.endsWith("calendar.json"); i += 2) {
          text = text.replace(replacements[i], replacements[i + 1]);
        }
        Files.writeString(target.resolve(f.getFileName()), text);
        if (f.endsWith("manifest.json")) {
          manifest = (ObjectNode) JSON.readTree(text);
        }
      }
    }
    pin(target, manifest);
    return target;
  }

  static void pin(Path set, ObjectNode manifest) throws IOException {
    List<JsonNode> pinned = new ArrayList<>(List.of(manifest.get("calendar"), manifest.get("policy")));
    manifest.get("batches").forEach(pinned::add);
    for (JsonNode p : pinned) {
      ((ObjectNode) p).put("sha256", sha256(Files.readAllBytes(set.resolve(p.get("file").asText()))));
    }
    JSON.writeValue(set.resolve("manifest.json").toFile(), manifest);
  }

  /** The set of 6 January moved one session on, so it opens on 6 and closes on 7 January. */
  Path thirdDay() throws IOException {
    return changed(nextDay, "third", "2025-01-07", "2025-01-08", "2025-01-06", "2025-01-07", "2025-01-03", "2025-01-06");
  }

  /** Like thirdDay, but it follows from the set of 6 January, so it reconciles. */
  Path tuesday() throws IOException {
    return changed(thirdDay(), "tuesday", "243.36", "240.00", "1.0299", "1.0300", "0.82993", "0.83000",
        "10988.00", "13397.00", "8579.00", "10988.00", ",100\n", ",90\n", ",110\n", ",100\n");
  }

  /** A corrected calendar on which the exchange was closed on 6 January. */
  Path withoutMonday() throws IOException {
    Path corrected = made.resolve("without-monday.json");
    Files.writeString(corrected, Files.readString(EXAMPLES.resolve("batches/calendar.json")).replaceAll("\\s", "")
        .replace("{\"date\":\"2025-01-06\",\"close\":\"16:00\"},", "")
        .replace("\"closures\":[", "\"closures\":[\"2025-01-06\",").replace("example-1", "example-2"));
    return corrected;
  }

  /** The set of 6 January moved to 7 January, still opening on the 3rd, as that calendar has it. */
  Path fridayToTuesday() throws IOException {
    Path set = changed(nextDay, "friday-to-tuesday", "2025-01-07", "2025-01-08", "2025-01-06", "2025-01-07");
    Files.copy(withoutMonday(), set.resolve("calendar.json"), StandardCopyOption.REPLACE_EXISTING);
    pin(set, (ObjectNode) JSON.readTree(set.resolve("manifest.json").toFile()));
    return set;
  }

  void replaceInNextDay(String file, String from, String to) throws IOException {
    Files.writeString(nextDay.resolve(file), Files.readString(nextDay.resolve(file)).replace(from, to));
    pin(nextDay, (ObjectNode) JSON.readTree(nextDay.resolve("manifest.json").toFile()));
  }
}
