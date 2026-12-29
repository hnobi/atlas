package atlas.cli;

import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchResult;
import atlas.ingestion.BatchRow;
import atlas.ingestion.ExcludedEvent;
import atlas.ingestion.Problem;
import atlas.ingestion.RunManifest;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Renders a validation result. Row contents may be private, so they appear only if a preview is asked for. */
final class ValidationWriter {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int PREVIEW_ROWS = 20;

  private ValidationWriter() {}

  static String report(ValidationResult result, String manifestSha256, String buildVersion, boolean preview) {
    RunManifest m = result.manifest();
    ObjectNode root = JSON.createObjectNode();
    root.put("status", result.accepted() ? "ACCEPTED" : "INVALID");
    root.put("organisation", m.organisation());
    root.put("book", m.book());
    root.put("opening_session", m.openingSession().toString());
    root.put("opening_close", result.calendar().closeOf(m.openingSession()).toString());
    root.put("closing_session", m.closingSession().toString());
    root.put("closing_close", result.calendar().closeOf(m.closingSession()).toString());
    root.put("knowledge_cutoff", m.knowledgeCutoff().toString());
    root.put("manifest_sha256", manifestSha256);
    root.put("build_version", buildVersion);
    root.putObject("calendar")
        .put("id", result.calendar().id())
        .put("version", result.calendar().version())
        .put("source", result.calendar().source())
        .put("sha256", m.calendarSha256());
    ArrayNode batches = root.putArray("batches");
    result.batches().forEach(b -> write(batches.addObject(), result, b, preview));
    ArrayNode excluded = root.putArray("excluded_events");
    for (ExcludedEvent e : result.excluded()) {
      excluded.addObject()
          .put("file", e.file())
          .put("row", e.row().number())
          .put("line", e.row().line())
          .put("reason", e.reason().name());
    }
    ArrayNode errors = root.putArray("errors");
    for (Problem p : result.problems()) {
      errors.addObject()
          .put("code", p.code().name())
          .put("file", p.file())
          .put("row", p.row())
          .put("line", p.line())
          .put("column", p.column())
          .put("message", p.message());
    }
    return ReportWriter.render(root);
  }

  private static void write(ObjectNode node, ValidationResult result, BatchResult batch, boolean preview) {
    BatchManifest m = batch.manifest();
    node.put("role", m.role().name())
        .put("session", m.session().toString())
        .put("file", m.file())
        .put("producing_system", m.producingSystem())
        .put("export_id", m.exportId())
        .put("exported_at", m.exportedAt().toString())
        .put("received_at", m.receivedAt().toString())
        .put("mapping_version", m.mappingVersion())
        .put("sha256", m.sha256())
        .put("rows_declared", m.rowCount());
    if (batch.rows() == null) {
      // Not zero: we do not know what the file holds.
      node.putNull("rows_read").putNull("rows_accepted").putNull("rows_rejected");
      return;
    }
    Map<Integer, List<Problem>> byRow = result.rowProblems(batch);
    node.put("rows_read", batch.rows().size())
        .put("rows_accepted", batch.rows().stream().filter(r -> !byRow.containsKey(r.number())).count())
        .put("rows_rejected", byRow.size());
    if (preview) {
      ArrayNode rows = node.putArray("preview");
      batch.rows().stream().limit(PREVIEW_ROWS)
          .forEach(r -> write(rows.addObject(), r, byRow.getOrDefault(r.number(), List.of())));
    }
  }

  private static void write(ObjectNode node, BatchRow row, List<Problem> problems) {
    node.put("row", row.number()).put("line", row.line());
    ObjectNode values = node.putObject("values");
    row.values().forEach(values::put);
    ArrayNode columns = node.putArray("error_columns");
    problems.stream().map(Problem::column).filter(Objects::nonNull).distinct().forEach(columns::add);
  }
}
