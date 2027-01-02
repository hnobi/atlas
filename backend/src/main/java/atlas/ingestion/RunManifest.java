package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;
import static atlas.ingestion.StrictJson.array;
import static atlas.ingestion.StrictJson.date;
import static atlas.ingestion.StrictJson.instant;
import static atlas.ingestion.StrictJson.optionalText;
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
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The complete, pinned set of inputs for one run. Version 1 comes from outside and mixes what a source states with what
 * somebody else saw or decided. Only Atlas writes version 2, which keeps the three apart. See docs/adr/0022.
 */
public record RunManifest(
    int version,
    String organisation,
    String book,
    LocalDate openingSession,
    LocalDate closingSession,
    Instant knowledgeCutoff,
    String calendarFile,
    String calendarSha256,
    String policyFile,
    String policySha256,
    @Nullable FxPolicyFiles fxPolicies,
    List<BatchManifest> batches) {
  /** A file and its content. */
  public record Pin(String file, String sha256) {}

  /** Only for a method that has FX policies. */
  public record FxPolicyFiles(Pin opening, Pin closing) {}

  /** The version that Atlas writes. */
  public static final int GENERATED = 2;

  private static final Set<String> FIELDS = Set.of("organisation", "book", "opening_session", "closing_session",
      "knowledge_cutoff", "calendar", "policy", "fx_policy", "batches");
  private static final Set<String> GENERATED_FIELDS =
      Stream.concat(FIELDS.stream(), Stream.of("manifest_version")).collect(Collectors.toUnmodifiableSet());
  private static final Set<String> BATCH_FIELDS = Set.of("role", "organisation", "book", "session", "file",
      "producing_system", "export_id", "exported_at", "received_at", "sha256", "row_count", "mapping_version",
      "coverage");

  private static final ObjectMapper JSON = new ObjectMapper();

  public RunManifest {
    batches = List.copyOf(batches);
  }

  public boolean isGenerated() {
    return version == GENERATED;
  }

  /** The file that says this. The same set always gives the same bytes. What a source did not state is left out. */
  public SourceFile write() {
    require(isGenerated(), "Only a manifest of version " + GENERATED + " is written");
    ObjectNode root = JSON.createObjectNode().put("manifest_version", version).put("organisation", organisation)
        .put("book", book).put("opening_session", openingSession.toString())
        .put("closing_session", closingSession.toString()).put("knowledge_cutoff", knowledgeCutoff.toString());
    root.putObject("calendar").put("file", calendarFile).put("sha256", calendarSha256);
    root.putObject("policy").put("file", policyFile).put("sha256", policySha256);
    if (fxPolicies != null) {
      write(root, fxPolicies);
    }
    ArrayNode all = root.putArray("batches");
    for (BatchManifest b : batches) {
      ObjectNode batch = all.addObject().put("file", b.file());
      ObjectNode decided = batch.putObject("decided").put("role", b.role().name())
          .put("session", b.session().toString()).put("producing_system", b.producingSystem())
          .put("mapping_version", b.mappingVersion());
      if (b.original() != null) {
        decided.put("mapping_sha256", b.original().mappingSha256());
        if (!b.original().instruments().isEmpty()) {
          b.original().instruments().forEach(decided.putArray("instruments")::add);
        }
      }
      if (b.completeConfirmedBy() != null) {
        decided.put("complete_confirmed_by", b.completeConfirmedBy());
      }
      ObjectNode observed = batch.putObject("observed").put("name", b.originalName()).put("sha256", b.sha256())
          .put("received_at", b.receivedAt().toString());
      if (b.rowsObserved() != null) {
        observed.put("row_count", b.rowsObserved());
      }
      if (b.original() != null) {
        observed.putObject("original").put("sha256", b.original().sha256()).put("row_count", b.original().rowCount());
      }
      ObjectNode declared = batch.putObject("declared");
      if (b.exportId() != null) {
        declared.put("export_id", b.exportId());
      }
      if (b.exportedAt() != null) {
        declared.put("exported_at", b.exportedAt().toString());
      }
      if (b.rowCount() != null) {
        declared.put("row_count", b.rowCount());
      }
      if (b.coverage() != null) {
        declared.put("coverage", b.coverage());
      }
    }
    return SourceFile.of((root.toPrettyString() + "\n").getBytes(StandardCharsets.UTF_8));
  }

  private static void write(ObjectNode root, FxPolicyFiles policies) {
    ObjectNode both = root.putObject("fx_policy");
    both.putObject("opening").put("file", policies.opening().file()).put("sha256", policies.opening().sha256());
    both.putObject("closing").put("file", policies.closing().file()).put("sha256", policies.closing().sha256());
  }

  /** The manifest of a stored run with the FX policies it did not need, to try a newer method on it. */
  public static SourceFile with(SourceFile manifest, FxPolicyFiles policies, Instant knowledgeCutoff) {
    ObjectNode root = (ObjectNode) StrictJson.parse(manifest.content());
    write(root.put("knowledge_cutoff", knowledgeCutoff.toString()), policies);
    return SourceFile.of(root.toString().getBytes(StandardCharsets.UTF_8));
  }

  static RunManifest read(byte[] content) {
    JsonNode root = StrictJson.parse(content);
    JsonNode version = root.get("manifest_version");
    boolean generated = version != null;
    require(!generated || version.isInt() && version.intValue() == GENERATED,
        "manifest.manifest_version must be " + GENERATED + ", and is left out of version 1");
    requireOnly(root, generated ? GENERATED_FIELDS : FIELDS, "manifest");
    JsonNode calendar = root.get("calendar");
    requireOnly(calendar, Set.of("file", "sha256"), "calendar");
    JsonNode policy = root.get("policy");
    requireOnly(policy, Set.of("file", "sha256"), "policy");
    String organisation = label(root, "organisation", "manifest");
    String book = label(root, "book", "manifest");
    List<BatchManifest> batches = new ArrayList<>();
    for (JsonNode node : array(root, "batches", "manifest")) {
      String where = "batches[" + batches.size() + "]";
      batches.add(generated ? generated(node, organisation, book, where) : batch(node, where));
    }
    return new RunManifest(generated ? GENERATED : 1, organisation, book,
        date(root, "opening_session", "manifest"), date(root, "closing_session", "manifest"),
        instant(root, "knowledge_cutoff", "manifest"), label(calendar, "file", "calendar"),
        label(calendar, "sha256", "calendar"), label(policy, "file", "policy"), label(policy, "sha256", "policy"),
        root.has("fx_policy") ? fxPolicies(root.get("fx_policy")) : null, batches);
  }

  private static FxPolicyFiles fxPolicies(JsonNode node) {
    requireOnly(node, Set.of("opening", "closing"), "fx_policy");
    return new FxPolicyFiles(pin(node.get("opening"), "fx_policy.opening"), pin(node.get("closing"), "fx_policy.closing"));
  }

  private static Pin pin(JsonNode node, String where) {
    requireOnly(node, Set.of("file", "sha256"), where);
    return new Pin(label(node, "file", where), label(node, "sha256", where));
  }

  private static BatchManifest batch(JsonNode node, String where) {
    requireOnly(node, BATCH_FIELDS, where);
    return new BatchManifest(role(text(node, "role", where), where), label(node, "organisation", where),
        label(node, "book", where), date(node, "session", where), label(node, "file", where),
        label(node, "producing_system", where), label(node, "export_id", where),
        instant(node, "exported_at", where), instant(node, "received_at", where), label(node, "sha256", where),
        rows(node, where), label(node, "mapping_version", where), label(node, "coverage", where), null, null, null,
        null);
  }

  private static BatchManifest generated(JsonNode node, String organisation, String book, String where) {
    requireOnly(node, Set.of("file", "decided", "observed", "declared"), where);
    JsonNode decided = node.get("decided");
    String decision = where + ".decided";
    requireOnly(decided, Set.of("role", "session", "producing_system", "mapping_version", "mapping_sha256",
        "instruments", "complete_confirmed_by"), decision);
    JsonNode observed = node.get("observed");
    String observation = where + ".observed";
    requireOnly(observed, Set.of("name", "sha256", "received_at", "row_count", "original"), observation);
    JsonNode declared = node.get("declared");
    String declaration = where + ".declared";
    requireOnly(declared, Set.of("export_id", "exported_at", "row_count", "coverage"), declaration);
    return new BatchManifest(role(text(decided, "role", decision), decision), organisation, book,
        date(decided, "session", decision), label(node, "file", where), label(decided, "producing_system", decision),
        optionalText(declared, "export_id", declaration),
        declared.has("exported_at") ? instant(declared, "exported_at", declaration) : null,
        instant(observed, "received_at", observation), label(observed, "sha256", observation),
        declared.has("row_count") ? rows(declared, declaration) : null, label(decided, "mapping_version", decision),
        optionalText(declared, "coverage", declaration), optionalText(decided, "complete_confirmed_by", decision),
        label(observed, "name", observation), observed.has("row_count") ? rows(observed, observation) : null,
        original(decided, observed, where));
  }

  private static BatchManifest.@Nullable Original original(JsonNode decided, JsonNode observed, String where) {
    require(decided.has("mapping_sha256") == observed.has("original"),
        where + " must name both the original and its mapping, or neither");
    require(!decided.has("instruments") || observed.has("original"), where + " names instruments without an original");
    if (!observed.has("original")) {
      return null;
    }
    JsonNode original = observed.get("original");
    String place = where + ".observed.original";
    requireOnly(original, Set.of("sha256", "row_count"), place);
    return new BatchManifest.Original(label(original, "sha256", place), rows(original, place),
        label(decided, "mapping_sha256", where + ".decided"), instruments(decided, where + ".decided"));
  }

  private static List<String> instruments(JsonNode decided, String where) {
    List<String> names = new ArrayList<>();
    if (decided.has("instruments")) {
      for (JsonNode n : array(decided, "instruments", where)) {
        require(n.isTextual() && !n.textValue().isBlank(), where + ".instruments must hold strings");
        names.add(n.textValue());
      }
      require(!names.isEmpty(), where + ".instruments is left out if there are none");
    }
    return names;
  }

  private static int rows(JsonNode node, String where) {
    JsonNode rows = node.get("row_count");
    require(rows != null && rows.isInt() && rows.intValue() >= 0, where + ".row_count must be a whole number");
    return rows.intValue();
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
