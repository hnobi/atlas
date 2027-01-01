package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;
import static atlas.ingestion.StrictJson.array;
import static atlas.ingestion.StrictJson.date;
import static atlas.ingestion.StrictJson.instant;
import static atlas.ingestion.StrictJson.requireOnly;
import static atlas.ingestion.StrictJson.text;

import atlas.domain.InvalidInputException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The complete, pinned set of inputs for one run. */
public record RunManifest(
    String organisation,
    String book,
    LocalDate openingSession,
    LocalDate closingSession,
    Instant knowledgeCutoff,
    String calendarFile,
    String calendarSha256,
    String policyFile,
    String policySha256,
    List<BatchManifest> batches) {
  private static final Set<String> FIELDS = Set.of("organisation", "book", "opening_session", "closing_session",
      "knowledge_cutoff", "calendar", "policy", "batches");
  private static final Set<String> BATCH_FIELDS = Set.of("role", "organisation", "book", "session", "file",
      "producing_system", "export_id", "exported_at", "received_at", "sha256", "row_count", "mapping_version",
      "coverage");

  private static final ObjectMapper JSON = new ObjectMapper();

  public RunManifest {
    batches = List.copyOf(batches);
  }

  /** The file that says this. The same set always gives the same bytes. */
  public SourceFile write() {
    ObjectNode root = JSON.createObjectNode().put("organisation", organisation).put("book", book)
        .put("opening_session", openingSession.toString()).put("closing_session", closingSession.toString())
        .put("knowledge_cutoff", knowledgeCutoff.toString());
    root.putObject("calendar").put("file", calendarFile).put("sha256", calendarSha256);
    root.putObject("policy").put("file", policyFile).put("sha256", policySha256);
    ArrayNode all = root.putArray("batches");
    for (BatchManifest b : batches) {
      all.addObject().put("role", b.role().name()).put("organisation", b.organisation()).put("book", b.book())
          .put("session", b.session().toString()).put("file", b.file()).put("producing_system", b.producingSystem())
          .put("export_id", b.exportId()).put("exported_at", b.exportedAt().toString())
          .put("received_at", b.receivedAt().toString()).put("sha256", b.sha256()).put("row_count", b.rowCount())
          .put("mapping_version", b.mappingVersion()).put("coverage", b.coverage());
    }
    return SourceFile.of((root.toPrettyString() + "\n").getBytes(StandardCharsets.UTF_8));
  }

  static RunManifest read(byte[] content) {
    JsonNode root = StrictJson.parse(content);
    requireOnly(root, FIELDS, "manifest");
    JsonNode calendar = root.get("calendar");
    requireOnly(calendar, Set.of("file", "sha256"), "calendar");
    JsonNode policy = root.get("policy");
    requireOnly(policy, Set.of("file", "sha256"), "policy");
    List<BatchManifest> batches = new ArrayList<>();
    for (JsonNode node : array(root, "batches", "manifest")) {
      batches.add(batch(node, "batches[" + batches.size() + "]"));
    }
    return new RunManifest(label(root, "organisation", "manifest"), label(root, "book", "manifest"),
        date(root, "opening_session", "manifest"), date(root, "closing_session", "manifest"),
        instant(root, "knowledge_cutoff", "manifest"), label(calendar, "file", "calendar"),
        label(calendar, "sha256", "calendar"), label(policy, "file", "policy"), label(policy, "sha256", "policy"),
        batches);
  }

  private static BatchManifest batch(JsonNode node, String where) {
    requireOnly(node, BATCH_FIELDS, where);
    JsonNode rows = node.get("row_count");
    require(rows != null && rows.isInt() && rows.intValue() >= 0, where + ".row_count must be a whole number");
    return new BatchManifest(role(text(node, "role", where), where), label(node, "organisation", where),
        label(node, "book", where), date(node, "session", where), label(node, "file", where),
        label(node, "producing_system", where), label(node, "export_id", where),
        instant(node, "exported_at", where), instant(node, "received_at", where), label(node, "sha256", where),
        rows.intValue(), label(node, "mapping_version", where), label(node, "coverage", where));
  }

  private static Role role(String name, String where) {
    for (Role role : Role.values()) {
      if (role.name().equals(name)) {
        return role;
      }
    }
    throw new InvalidInputException(where + ".role is not a known file role");
  }

  private static String label(JsonNode node, String field, String where) {
    return requireText(text(node, field, where), where + "." + field);
  }
}
