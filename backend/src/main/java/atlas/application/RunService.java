package atlas.application;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.BookStore.StoredManifest;
import atlas.adapters.Database;
import atlas.adapters.JobStore;
import atlas.adapters.RunStore;
import atlas.adapters.RunStore.Accepted;
import atlas.adapters.RunStore.BookKey;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.Inputs;
import atlas.application.RefusedException.Kind;
import atlas.domain.ClosingBook;
import atlas.domain.InvalidInputException;
import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.InputFiles;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.ReportWriter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** Accepts batch sets as stored runs and calculates them. Calculation happens outside any transaction. */
public final class RunService {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration LEASE = Duration.ofMinutes(5);
  private static final String COMMAND_LINE = "command line";

  /** Either a run, or the validation result of a set that was refused and not stored. */
  public record Submission(Accepted run, boolean created, ValidationResult refused, String manifestSha256) {}

  public record Processed(UUID runId, String dataState, String error) {}

  public record Recheck(String storedSha256, String recalculatedSha256) {
    public boolean matches() {
      return storedSha256.equals(recalculatedSha256);
    }
  }

  private record Calculated(RunStore.Result result, ClosingBook close) {}

  private final Database database;

  public RunService(Database database) {
    this.database = database;
  }

  public void register(String organisation, String book) {
    InvalidInputException.requireText(organisation, "Organisation");
    InvalidInputException.requireText(book, "Book");
    database.inTransaction(c -> {
      RunStore.register(c, organisation, book);
      return null;
    });
  }

  public void registerPolicy(String organisation, String book, Path path) {
    SourceFile file = SourceFile.read(path);
    database.inTransaction(c -> {
      References.registerPolicy(c, registered(c, organisation, book), organisation, book, file);
      return null;
    });
  }

  public void registerCalendar(String organisation, String book, Path path) {
    SourceFile file = SourceFile.read(path);
    database.inTransaction(c -> {
      References.registerCalendar(c, registered(c, organisation, book), file);
      return null;
    });
  }

  static BookKey registered(Connection c, String organisation, String book) throws SQLException {
    return RunStore.lockBook(c, organisation, book).orElseThrow(
        () -> new InvalidInputException("This organisation and book are not registered"));
  }

  public Submission submit(Path path, Consumer<String> digests) {
    SourceFile manifestFile = SourceFile.read(path);
    digests.accept(manifestFile.sha256());
    HashMap<String, SourceFile> files = new HashMap<>();
    ValidationResult set = BatchValidator.validate(
        manifestFile, InputFiles.recording(InputFiles.in(path.toAbsolutePath().getParent()), files));
    if (!set.accepted()) {
      return new Submission(null, false, set, manifestFile.sha256());
    }
    RunManifest manifest = set.manifest();
    return database.inTransaction(c -> {
      BookKey book = registered(c, manifest.organisation(), manifest.book());
      Acceptance a = accept(c, book, manifest, new StoredManifest(null, false, manifestFile, files), COMMAND_LINE,
          () -> { });
      return new Submission(a.run(), a.created(), null, manifestFile.sha256());
    });
  }

  record Acceptance(Accepted run, boolean created) {}

  /**
   * Returns the existing run for the same inputs, or stores a new one. The check runs only before storing a
   * new one, and may refuse it. So may the book's policies and calendar, and a gap. The book must be locked.
   */
  static Acceptance accept(Connection c, BookKey book, RunManifest manifest, StoredManifest stored,
      String submittedBy, Runnable check) throws SQLException {
    UUID previous = RunStore.latestClosing(c, book, manifest.openingSession()).orElse(null);
    String canonical = canonical(manifest, previous, stored.repeated() ? stored.id() : null);
    String digest = SourceFile.of(canonical.getBytes(StandardCharsets.UTF_8)).sha256();
    Optional<Accepted> existing = RunStore.findRun(c, book, digest);
    if (existing.isPresent()) {
      return new Acceptance(existing.get(), false);
    }
    check.run();
    References.check(c, book, manifest);
    if (previous == null && RunStore.leavesGap(c, book, manifest.openingSession(), manifest.closingSession())) {
      throw new RefusedException(Kind.CONFLICT, "PREVIOUS_SESSION_MISSING", "The sessions between "
          + manifest.openingSession() + " and this book's other runs must be calculated first");
    }
    return new Acceptance(RunStore.insertRun(c, book, manifest, stored.manifest(), stored.files(), previous, canonical,
        digest, Build.version(), submittedBy, stored.id()), true);
  }

  /**
   * What makes two submissions the same run: every input, the build and the run it opens from. JSON layout
   * and the order of the batches do not matter. Files imported again after being replaced count as new.
   */
  private static String canonical(RunManifest m, UUID previousRunId, UUID repeatedImport) {
    ObjectNode root = JSON.createObjectNode()
        .put("build_version", Build.version())
        .put("organisation", m.organisation())
        .put("book", m.book())
        .put("opening_session", m.openingSession().toString())
        .put("closing_session", m.closingSession().toString())
        .put("knowledge_cutoff", m.knowledgeCutoff().toString())
        .put("previous_run_id", previousRunId == null ? null : previousRunId.toString())
        .put("calendar_file", m.calendarFile())
        .put("calendar_sha256", m.calendarSha256())
        .put("policy_file", m.policyFile())
        .put("policy_sha256", m.policySha256());
    if (repeatedImport != null) {
      root.put("repeated_import", repeatedImport.toString());
    }
    ArrayNode batches = root.putArray("batches");
    m.batches().stream()
        .sorted(Comparator.comparing(BatchManifest::role).thenComparing(BatchManifest::session))
        .forEach(b -> batches.addObject()
            .put("role", b.role().name())
            .put("session", b.session().toString())
            .put("file", b.file())
            .put("sha256", b.sha256())
            .put("producing_system", b.producingSystem())
            .put("export_id", b.exportId())
            .put("exported_at", b.exportedAt().toString())
            .put("received_at", b.receivedAt().toString())
            .put("mapping_version", b.mappingVersion()));
    return root.toString();
  }

  /** Processes ready jobs until none are left. */
  public List<Processed> work(String worker) {
    JobStore jobs = new JobStore(database, LEASE);
    List<Processed> processed = new ArrayList<>();
    for (Optional<JobStore.Claim> next = jobs.claim(worker); next.isPresent(); next = jobs.claim(worker)) {
      JobStore.Claim claim = next.get();
      try {
        Inputs inputs = inputs(claim.runId());
        Calculated calculated = calculate(inputs);
        boolean stored = jobs.complete(claim, c -> RunStore.insertResult(
            c, inputs.organisationId(), claim.runId(), calculated.result(), calculated.close()));
        processed.add(new Processed(claim.runId(), calculated.result().dataState(),
            stored ? null : "Lease lost, result discarded"));
      } catch (RuntimeException e) {
        // The class only: a message could contain input data.
        jobs.fail(claim, e.getClass().getSimpleName());
        processed.add(new Processed(claim.runId(), null, e.getClass().getSimpleName()));
      }
    }
    return processed;
  }

  /** Recalculates a run from its stored inputs and compares the report with the stored one. */
  public Recheck recheck(UUID runId) {
    RunStore.Result stored = result(runId);
    return new Recheck(digest(stored.report()), digest(calculate(inputs(runId)).result().report()));
  }

  /** Runs whose stored inputs no longer give the stored figures. The build version may differ. */
  public List<UUID> unreproducible(List<UUID> finished) {
    return finished.stream()
        .filter(id -> !sameFigures(calculate(inputs(id)).result().report(), result(id).report())).toList();
  }

  public RunStore.Result result(UUID runId) {
    return database.inTransaction(c -> RunStore.result(c, runId))
        .orElseThrow(() -> new InvalidInputException("There is no result for this run"));
  }

  public List<HistoryEntry> history(String organisation, String book) {
    return database.inTransaction(c -> RunStore.history(c, organisation, book));
  }

  private Inputs inputs(UUID runId) {
    Inputs inputs = database.inTransaction(c -> RunStore.inputs(c, runId))
        .orElseThrow(() -> new InvalidInputException("There is no such run"));
    require(SourceFile.of(inputs.manifest().content()).sha256().equals(inputs.manifest().sha256()),
        "Stored manifest is damaged");
    return inputs;
  }

  /**
   * Recalculates a run from its stored files. Refuses if anything but the build version differs from the
   * stored report, because an explanation must be of the figures people have seen.
   */
  Evidence evidence(UUID runId) {
    BatchSession session = session(inputs(runId));
    if (session.result() == null) {
      throw new RefusedException(Kind.NOT_FOUND, "NO_FIGURES", "This run's inputs were invalid, so it has no figures");
    }
    if (!sameFigures(ReportWriter.render(session.report()), result(runId).report())) {
      throw new RefusedException(Kind.CONFLICT, "NOT_REPRODUCIBLE",
          "This version of Atlas does not reproduce the stored report, so it cannot explain it");
    }
    return new Evidence(session.set(), session.result());
  }

  private static boolean sameFigures(String recalculated, String stored) {
    try {
      ObjectNode ours = (ObjectNode) JSON.readTree(recalculated);
      ObjectNode theirs = (ObjectNode) JSON.readTree(stored);
      ours.remove("build_version");
      theirs.remove("build_version");
      return ours.equals(theirs);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("A stored report is not JSON", e);
    }
  }

  /** The parsed files of a run, whatever its outcome. */
  ValidationResult parsed(UUID runId) {
    Inputs inputs = inputs(runId);
    return BatchValidator.validateStored(inputs.manifest(), InputFiles.of(inputs.files()));
  }

  private BatchSession session(Inputs inputs) {
    BatchSession session = BatchSession.stored(inputs.manifest(), InputFiles.of(inputs.files()));
    if (inputs.previousRunId() != null) {
      session = session.openedFrom(
          database.inTransaction(c -> RunStore.closingBook(c, inputs.previousRunId())).orElse(null));
    }
    return session;
  }

  private Calculated calculate(Inputs inputs) {
    BatchSession session = session(inputs);
    String report = ReportWriter.render(session.report());
    if (session.result() == null) {
      return new Calculated(new RunStore.Result("INVALID", "UNAVAILABLE", report), null);
    }
    return new Calculated(new RunStore.Result(session.result().dataStatus().name(),
        session.result().riskStatus().name(), report), session.result().closingBook());
  }

  private static String digest(String report) {
    return SourceFile.of(report.getBytes(StandardCharsets.UTF_8)).sha256();
  }
}
