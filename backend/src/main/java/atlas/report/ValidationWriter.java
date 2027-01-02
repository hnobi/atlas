package atlas.report;

import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchResult;
import atlas.ingestion.BatchRow;
import atlas.ingestion.ExcludedEvent;
import atlas.ingestion.FxPolicy;
import atlas.ingestion.Problem;
import atlas.ingestion.RunManifest;
import atlas.ingestion.ValidationResult;
import atlas.integration.Mapping;
import atlas.integration.Reading;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Renders a validation result. Row contents may be private, so they appear only if a preview is asked for. */
public final class ValidationWriter {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int PREVIEW_ROWS = 20;

  private ValidationWriter() {}

  public static String report(ValidationResult result, String manifestSha256, String buildVersion, boolean preview) {
    return ReportWriter.render(validationReport(result, manifestSha256, buildVersion, preview));
  }

  public static ObjectNode validationReport(
      ValidationResult result, String manifestSha256, String buildVersion, boolean preview) {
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
    writeRules(root, result);
    ArrayNode batches = root.putArray("batches");
    result.batches().forEach(b -> write(batches.addObject(), result, b, preview));
    writeExcluded(root, result);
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
    return root;
  }

  /** What a close report needs to be traced back to its files. */
  static void writeInputs(ObjectNode node, ValidationResult set) {
    node.put("knowledge_cutoff", set.manifest().knowledgeCutoff().toString());
    writeRules(node, set);
    ArrayNode batches = node.putArray("batches");
    for (BatchResult b : set.batches()) {
      batches.addObject()
          .put("role", b.manifest().role().name())
          .put("session", b.manifest().session().toString())
          .put("file", b.manifest().file())
          .put("producing_system", b.manifest().producingSystem())
          .put("sha256", b.manifest().sha256())
          .put("rows", b.rows().size());
    }
    writeExcluded(node, set);
  }

  private static void writeRules(ObjectNode node, ValidationResult set) {
    node.putObject("calendar")
        .put("id", set.calendar().id())
        .put("version", set.calendar().version())
        .put("source", set.calendar().source())
        .put("sha256", set.manifest().calendarSha256());
    node.putObject("policy")
        .put("id", set.mandate().id())
        .put("version", set.mandate().version())
        .put("source", set.mandate().source())
        .put("profile", set.mandate().profile().name())
        .put("sha256", set.manifest().policySha256());
    if (set.fxPolicies() != null) {
      ObjectNode both = node.putObject("fx_policy");
      writeFxPolicy(both.putObject("opening"), set.fxPolicies().opening(), set.manifest().fxPolicies().opening());
      writeFxPolicy(both.putObject("closing"), set.fxPolicies().closing(), set.manifest().fxPolicies().closing());
    }
  }

  private static void writeFxPolicy(ObjectNode node, FxPolicy policy, RunManifest.Pin file) {
    node.put("id", policy.id())
        .put("version", policy.version())
        .put("source", policy.source())
        .put("fixing", policy.fixing())
        .put("rate_type", policy.rateType().name())
        .put("sha256", file.sha256());
  }

  /** How a mapping reads an export. Every row that did not become a canonical one is listed. */
  public static String reading(Mapping mapping, Reading reading, String sha256) {
    ObjectNode root = JSON.createObjectNode().put("mapping", mapping.label()).put("source", mapping.source())
        .put("role", mapping.role().name()).put("original_sha256", sha256)
        .put("status", reading.rejected().isEmpty() ? "READABLE" : "REJECTED")
        .put("rows_sent", reading.dataRows()).put("rows_rejected", reading.rejected().size())
        .put("rows_made", reading.origins().size());
    if (reading.rejected().isEmpty()) {
      root.put("canonical_sha256", reading.result().sha256());
    }
    ArrayNode unused = root.putArray("unused_columns");
    reading.unused().forEach(unused::add);
    ArrayNode rejected = root.putArray("rejected");
    for (Reading.Row row : reading.rejected()) {
      for (Reading.Cause cause : row.causes()) {
        rejected.addObject().put("row", row.number()).put("line", row.line()).put("column", cause.column())
            .put("message", cause.message());
      }
    }
    ArrayNode skipped = root.putArray("skipped");
    reading.skipped().forEach(
        r -> skipped.addObject().put("row", r.number()).put("line", r.line()).put("reason", r.skipped()));
    ArrayNode rows = root.putArray("preview");
    reading.rows().stream().filter(r -> !r.results().isEmpty()).limit(PREVIEW_ROWS).forEach(r -> {
      ArrayNode made = rows.addObject().put("row", r.number()).put("line", r.line()).putArray("made");
      r.results().forEach(values -> values.forEach(made.addObject()::put));
    });
    return ReportWriter.render(root);
  }

  private static void writeExcluded(ObjectNode node, ValidationResult set) {
    ArrayNode excluded = node.putArray("excluded_events");
    for (ExcludedEvent e : set.excluded()) {
      excluded.addObject()
          .put("file", e.file())
          .put("row", e.row().number())
          .put("line", e.row().line())
          .put("reason", e.reason().name());
    }
  }

  private static void write(ObjectNode node, ValidationResult result, BatchResult batch, boolean preview) {
    BatchManifest m = batch.manifest();
    node.put("role", m.role().name())
        .put("session", m.session().toString())
        .put("file", m.file())
        .put("producing_system", m.producingSystem())
        .put("export_id", m.exportId())
        .put("exported_at", m.exportedAt() == null ? null : m.exportedAt().toString())
        .put("received_at", m.receivedAt().toString())
        .put("mapping_version", m.mappingVersion())
        .put("sha256", m.sha256())
        .put("rows_declared", m.rowCount());
    if (m.completeConfirmedBy() != null) {
      node.put("complete_confirmed_by", m.completeConfirmedBy());
    }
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
