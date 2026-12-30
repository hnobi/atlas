package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import atlas.adapters.Database;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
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
      new PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"));

  @TempDir Path nextDay;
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
        "ATLAS_DB_USER", POSTGRES.getUsername(),
        "ATLAS_DB_PASSWORD", POSTGRES.getPassword());
    assertEquals(0, atlas("migrate").exit());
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

  Outcome atlas(String... args) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    int exit = Main.run(args, environment, new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
    String text = out.toString(StandardCharsets.UTF_8);
    assertNotEquals(3, exit, () -> err.toString(StandardCharsets.UTF_8));
    return new Outcome(exit, JSON.readTree(text), text);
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
    try (Connection c = Database.from(environment).open(); Statement s = c.createStatement();
        ResultSet r = s.executeQuery("select count(*) from " + table)) {
      r.next();
      return r.getLong(1);
    }
  }

  void sql(String statement) throws SQLException {
    try (Connection c = Database.from(environment).open(); Statement s = c.createStatement()) {
      s.execute(statement);
    }
  }
}
