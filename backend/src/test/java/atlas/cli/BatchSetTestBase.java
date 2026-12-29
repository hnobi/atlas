package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/** Starts each test from the accepted fabricated set, so a test only states what it changes. */
abstract class BatchSetTestBase {
  static final ObjectMapper JSON = new ObjectMapper();
  static final Path EXAMPLES = Path.of("..", "example");
  static final String AAPL = "US0378331005";

  @TempDir Path dir;

  record Outcome(int exit, JsonNode json, String text) {
    List<String> codes() {
      List<String> codes = new ArrayList<>();
      json.get("errors").forEach(e -> codes.add(e.get("code").asText()));
      return codes;
    }

    JsonNode onlyError() {
      assertEquals(1, json.get("errors").size(), text);
      return json.get("errors").get(0);
    }
  }

  @BeforeEach
  void copyAcceptedSet() throws IOException {
    try (Stream<Path> files = Files.list(EXAMPLES.resolve("batches"))) {
      for (Path f : files.toList()) {
        Files.copy(f, dir.resolve(f.getFileName()));
      }
    }
  }

  static Outcome run(String... args) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int exit = Main.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    String text = out.toString(StandardCharsets.UTF_8);
    return new Outcome(exit, JSON.readTree(text), text);
  }

  Outcome validate() throws IOException {
    return run("validate", dir.resolve("manifest.json").toString());
  }

  Outcome close() throws IOException {
    return run("close", dir.resolve("manifest.json").toString());
  }

  /** Changes the policy file and pins the new content. */
  void editPolicy(Consumer<ObjectNode> change) throws IOException {
    ObjectNode policy = (ObjectNode) JSON.readTree(dir.resolve("policy.json").toFile());
    change.accept(policy);
    byte[] content = JSON.writeValueAsBytes(policy);
    Files.write(dir.resolve("policy.json"), content);
    editManifest(m -> ((ObjectNode) m.get("policy")).put("sha256", sha256(content)));
  }

  /** Switches to the full profile with one external valuation row. */
  void supplyValuation(String row) throws IOException {
    editPolicy(p -> p.put("profile", "FULL").put("valuation_policy_id", "p1"));
    editManifest(m -> ((ArrayNode) m.get("batches")).add(batch(m, "control-cash.csv").deepCopy()
        .put("role", "EXTERNAL_VALUATION").put("file", "valuation.csv")));
    supply("valuation.csv", "session_date,book_value_gbp,net_flow_gbp,pnl_gbp,policy_id,source_id\n" + row + "\n", 1);
  }

  static String sha256(byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  void editManifest(Consumer<ObjectNode> change) throws IOException {
    Path path = dir.resolve("manifest.json");
    ObjectNode manifest = (ObjectNode) JSON.readTree(path.toFile());
    change.accept(manifest);
    JSON.writeValue(path.toFile(), manifest);
  }

  static ObjectNode batch(ObjectNode manifest, String file) {
    for (JsonNode b : manifest.get("batches")) {
      if (b.get("file").asText().equals(file)) {
        return (ObjectNode) b;
      }
    }
    throw new AssertionError(file);
  }

  void editBatch(String file, Consumer<ObjectNode> change) throws IOException {
    editManifest(m -> change.accept(batch(m, file)));
  }

  /** Replaces a file and attests the new content, as an honest source would. */
  void supply(String file, String text, int rows) throws IOException {
    Files.writeString(dir.resolve(file), text);
    editBatch(file, b -> b.put("sha256", sha256(text.getBytes(StandardCharsets.UTF_8))).put("row_count", rows));
  }

  void replace(String file, String from, String to) throws IOException {
    String text = Files.readString(dir.resolve(file));
    assertTrue(text.contains(from), from);
    String changed = text.replace(from, to);
    supply(file, changed, (int) changed.lines().count() - 1);
  }

  void append(String file, String row) throws IOException {
    String text = Files.readString(dir.resolve(file)) + row + "\n";
    supply(file, text, (int) text.lines().count() - 1);
  }

  void copyAgain() throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      for (Path f : files.toList()) {
        Files.delete(f);
      }
    }
    copyAcceptedSet();
  }
}
