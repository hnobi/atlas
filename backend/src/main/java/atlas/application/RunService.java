package atlas.application;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.BookStore.StoredManifest;
import atlas.adapters.Database;
import atlas.adapters.JobStore;
import atlas.adapters.MethodStore;
import atlas.adapters.ReferenceStore;
import atlas.adapters.RunStore;
import atlas.adapters.RunStore.Accepted;
import atlas.adapters.RunStore.BookKey;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.Inputs;
import atlas.adapters.SourceStore;
import atlas.application.RefusedException.Kind;
import atlas.domain.CloseResult;
import atlas.domain.InvalidInputException;
import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Rules;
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
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** Accepts batch sets as stored runs and calculates them. Calculation happens outside any transaction. */
public final class RunService {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration LEASE = Duration.ofMinutes(5);
  private static final String COMMAND_LINE = "command line";
  private static final String BUILD = "build_version";

  /** Either a run, or the validation result of a set that was refused and not stored. */
  public record Submission(Accepted run, boolean created, ValidationResult refused, String manifestSha256) {}

  public record Processed(UUID runId, String dataState, String error) {}

  public record Recheck(String storedSha256, String recalculatedSha256) {
    public boolean matches() {
      return storedSha256.equals(recalculatedSha256);
    }
  }

  private record Calculated(RunStore.Result result, @Nullable CloseResult close, RunManifest manifest) {}

  /**
   * Part of what identifies a run. It was the build version, which has always been this one. It is fixed now, so
   * that a later build finds the runs of an earlier one.
   */
  private static final String IDENTITY = "0.1.0-SNAPSHOT";

  private final Database database;
  private final Methods methods;

  public RunService(Database database) {
    this(database, Methods.RELEASED);
  }

  public RunService(Database database, Methods methods) {
    this.database = database;
    this.methods = methods;
  }

  Methods methods() {
    return methods;
  }

  /** A set and the method that judged it. */
  record Judged(Method method, ValidationResult set) {}

  /** Checks files by the rules of the session they close. Pass null if there is no such book. */
  Judged judge(UUID bookId, SourceFile manifest, InputFiles files, boolean arriving) {
    LocalDate closing = BatchValidator.manifest(manifest, arriving).closingSession();
    Method method = methods.choose(bookId == null ? Methods.FIRST
        : database.inTransaction(c -> MethodStore.method(c, bookId, closing)));
    return new Judged(method, method.validate(manifest, files, arriving));
  }

  /** A stored run as another method would have it. Files from before FX policies get those that apply now. */
  BatchSession under(int number, UUID runId) {
    Method method = methods.choose(number);
    Inputs inputs = inputs(runId);
    RunManifest manifest = BatchValidator.manifest(inputs.manifest(), false);
    if (!method.needsFxPolicy() || manifest.fxPolicies() != null) {
      return session(method, inputs);
    }
    try {
      return session(method, withFxPolicies(inputs, manifest));
    } catch (InvalidInputException e) {
      return new BatchSession(method, inputs.manifest(), null, null, e.getMessage());
    }
  }

  /** The cutoff moves to when the policies were recorded, which is after the run if they are new. */
  private Inputs withFxPolicies(Inputs inputs, RunManifest manifest) {
    record Applied(RunManifest.Pin pin, SourceFile file, Instant recordedAt) {}
    List<Applied> applied = database.inTransaction(c -> {
      BookKey book = registered(c, manifest.organisation(), manifest.book());
      Rules rules = ReferenceStore.rules(c, book.bookId());
      List<Applied> both = new ArrayList<>();
      for (LocalDate session : List.of(manifest.openingSession(), manifest.closingSession())) {
        Rules.Fx policy = rules.fxInForce(session, Instant.MAX).orElseThrow(
            () -> new InvalidInputException("No registered FX policy applied on " + session));
        SourceFile file = ReferenceStore.all(c, book.bookId(), ReferenceStore.Kind.FX_POLICY).stream().map(ReferenceStore.Reference::file)
            .filter(f -> f.sha256().equals(policy.sha256())).findFirst().orElseThrow();
        both.add(new Applied(new RunManifest.Pin("fx-policy-" + session + ".json", policy.sha256()), file,
            policy.policy().recordedAt()));
      }
      return both;
    });
    Map<String, SourceFile> files = new HashMap<>(inputs.files());
    Instant cutoff = manifest.knowledgeCutoff();
    for (Applied a : applied) {
      files.put(a.pin().file(), a.file());
      cutoff = a.recordedAt().isAfter(cutoff) ? a.recordedAt() : cutoff;
    }
    return new Inputs(inputs.organisationId(), inputs.previousRunId(), inputs.method(), RunManifest.with(
        inputs.manifest(), new RunManifest.FxPolicyFiles(applied.getFirst().pin(), applied.getLast().pin()), cutoff), files);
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
      References.registerPolicy(c, methods, registered(c, organisation, book), organisation, book, file);
      return null;
    });
  }

  public void registerFxPolicy(String organisation, String book, Path path) {
    SourceFile file = SourceFile.read(path);
    database.inTransaction(c -> {
      References.registerFxPolicy(c, methods, registered(c, organisation, book), organisation, book, file);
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
    BatchValidator.requireFromOutside(manifestFile);
    RunManifest declared = BatchValidator.manifest(manifestFile, true);
    UUID bookId = database.inTransaction(c -> RunStore.lockBook(c, declared.organisation(), declared.book()))
        .map(BookKey::bookId).orElse(null);
    Judged judged = judge(
        bookId, manifestFile, InputFiles.recording(InputFiles.in(path.toAbsolutePath().getParent()), files), true);
    ValidationResult set = judged.set();
    if (!set.accepted()) {
      return new Submission(null, false, set, manifestFile.sha256());
    }
    RunManifest manifest = set.manifest();
    return database.inTransaction(c -> {
      BookKey book = registered(c, manifest.organisation(), manifest.book());
      Acceptance a = accept(c, book, judged, new StoredManifest(null, false, manifestFile, files), COMMAND_LINE,
          () -> { });
      return new Submission(a.run(), a.created(), null, manifestFile.sha256());
    });
  }

  record Acceptance(Accepted run, boolean created) {}

  /**
   * Returns the existing run for the same inputs, or stores a new one. The check runs only before storing a
   * new one, and may refuse it. So may the book's policies and calendar, and a gap. The book must be locked.
   * An existing run keeps its method: new rules never reach old figures because files were sent again.
   */
  Acceptance accept(Connection c, BookKey book, Judged judged, StoredManifest stored,
      String submittedBy, Runnable check) throws SQLException {
    RunManifest manifest = judged.set().manifest();
    UUID previous = RunStore.latestClosing(c, book, manifest.openingSession()).orElse(null);
    String canonical = canonical(manifest, previous, stored.repeated() ? stored.id() : null);
    String digest = SourceFile.of(canonical.getBytes(StandardCharsets.UTF_8)).sha256();
    Optional<Accepted> existing = RunStore.findRun(c, book, digest);
    if (existing.isPresent()) {
      return new Acceptance(existing.get(), false);
    }
    check.run();
    if (MethodStore.method(c, book.bookId(), manifest.closingSession()) != judged.method().number()) {
      throw new RefusedException(Kind.CONFLICT, "METHOD_CHANGED",
          "The calculation method of this session was changed while its files were being checked. Try again");
    }
    References.check(c, book, manifest);
    if (previous == null && RunStore.leavesGap(c, book, manifest.openingSession(), manifest.closingSession())) {
      throw new RefusedException(Kind.CONFLICT, "PREVIOUS_SESSION_MISSING", "The sessions between "
          + manifest.openingSession() + " and this book's other runs must be calculated first");
    }
    return new Acceptance(RunStore.insertRun(c, book, manifest, stored.manifest(), stored.files(), previous, canonical,
        digest, judged.method().number(), Build.version(), submittedBy, stored.id()), true);
  }

  /**
   * What makes two submissions the same run: every input and the run it opens from. JSON layout
   * and the order of the batches do not matter, nor does the method. Files imported again after being replaced count as new.
   */
  private static String canonical(RunManifest m, UUID previousRunId, UUID repeatedImport) {
    ObjectNode root = JSON.createObjectNode()
        .put("build_version", IDENTITY)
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
    if (m.fxPolicies() != null) {
      ObjectNode both = root.putObject("fx_policy");
      both.putObject("opening").put("file", m.fxPolicies().opening().file()).put("sha256", m.fxPolicies().opening().sha256());
      both.putObject("closing").put("file", m.fxPolicies().closing().file()).put("sha256", m.fxPolicies().closing().sha256());
    }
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
            .put("exported_at", b.exportedAt() == null ? null : b.exportedAt().toString())
            .put("received_at", b.receivedAt().toString())
            .put("mapping_version", b.mappingVersion()));
    return root.toString();
  }

  /** Processes ready jobs until none are left. */
  public List<Processed> work(String worker) {
    return work(worker, () -> false);
  }

  /** The same, but takes no further job once told to stop. */
  public List<Processed> work(String worker, BooleanSupplier stopping) {
    JobStore jobs = new JobStore(database, LEASE, methods.numbers());
    List<Processed> processed = new ArrayList<>();
    while (!stopping.getAsBoolean()) {
      Optional<JobStore.Claim> next = jobs.claim(worker);
      if (next.isEmpty()) {
        break;
      }
      JobStore.Claim claim = next.get();
      try {
        Inputs inputs = inputs(claim.runId());
        Calculated calculated = calculate(inputs);
        boolean stored = jobs.complete(claim, c -> {
          RunStore.insertResult(c, inputs.organisationId(), claim.runId(), calculated.result(), calculated.close());
          if (calculated.close() != null) {
            SourceStore.record(c, inputs.organisationId(), claim.runId(), calculated.manifest());
          }
        });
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

  /**
   * Recalculates a run from its stored inputs with its own method and compares the report with the stored one,
   * byte for byte. The report names the build that wrote it, which is taken over and not compared.
   */
  public Recheck recheck(UUID runId) {
    String stored = result(runId).report();
    ObjectNode again = session(inputs(runId)).report();
    if (again.has(BUILD)) {
      again.set(BUILD, object(stored).get(BUILD));
    }
    return new Recheck(digest(stored), digest(ReportWriter.render(again)));
  }

  /** What could not be confirmed: runs that give other figures, and runs of a method this version does not have. */
  public record Unconfirmed(List<UUID> different, List<UUID> unsupported) {}

  public Unconfirmed unconfirmed(List<UUID> finished) {
    Unconfirmed found = new Unconfirmed(new ArrayList<>(), new ArrayList<>());
    for (UUID id : finished) {
      Inputs inputs = inputs(id);
      if (!methods.numbers().contains(inputs.method())) {
        found.unsupported().add(id);
      } else if (!sameFigures(calculate(inputs).result().report(), result(id).report())) {
        found.different().add(id);
      }
    }
    return found;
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
   * Recalculates a run from its stored files with its own method. Refuses if anything but the build version differs from the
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
    ObjectNode ours = object(recalculated);
    ObjectNode theirs = object(stored);
    ours.remove(BUILD);
    theirs.remove(BUILD);
    return ours.equals(theirs);
  }

  private static ObjectNode object(String report) {
    try {
      return (ObjectNode) JSON.readTree(report);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("A stored report is not JSON", e);
    }
  }

  /** The parsed files of a run, whatever its outcome. */
  ValidationResult parsed(UUID runId) {
    Inputs inputs = inputs(runId);
    return methods.of(inputs.method()).validate(inputs.manifest(), InputFiles.of(inputs.files()), false);
  }

  private BatchSession session(Inputs inputs) {
    return session(methods.of(inputs.method()), inputs);
  }

  private BatchSession session(Method method, Inputs inputs) {
    BatchSession session = BatchSession.stored(method, inputs.manifest(), InputFiles.of(inputs.files()));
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
      return new Calculated(new RunStore.Result("INVALID", "UNAVAILABLE", report), null, null);
    }
    return new Calculated(new RunStore.Result(session.result().dataStatus().name(),
        session.result().riskStatus().name(), report), session.result(), session.set().manifest());
  }

  private static String digest(String report) {
    return SourceFile.of(report.getBytes(StandardCharsets.UTF_8)).sha256();
  }
}
