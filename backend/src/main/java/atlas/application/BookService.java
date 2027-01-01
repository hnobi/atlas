package atlas.application;

import atlas.adapters.BookStore.BookStatus;
import atlas.adapters.BookStore.GrantedBook;
import atlas.adapters.BookStore.ImportEntry;
import atlas.adapters.BookStore.Receipt;
import atlas.adapters.BookStore.RequestKey;
import atlas.adapters.BookStore.StoredManifest;
import atlas.adapters.BookStore;
import atlas.adapters.Database;
import atlas.adapters.InvestigationStore.Note;
import atlas.adapters.InvestigationStore.Scenario;
import atlas.adapters.InvestigationStore;
import atlas.adapters.MappingStore;
import atlas.adapters.ReviewStore.Access;
import atlas.adapters.ReviewStore;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.NamedDigest;
import atlas.adapters.RunStore.Result;
import atlas.adapters.RunStore.RunFilter;
import atlas.adapters.RateStore;
import atlas.adapters.RunStore;
import atlas.adapters.ScheduleStore.Incident;
import atlas.adapters.ScheduleStore;
import atlas.adapters.SourceStore.Strength;
import atlas.adapters.SourceStore;
import atlas.application.BookRole.Action;
import atlas.application.RefusedException.Kind;
import atlas.application.RunService.Judged;
import atlas.domain.ClosingBook;
import atlas.domain.InvalidInputException;
import atlas.domain.Shocks;
import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchRow;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.InputFiles;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.integration.Mapping;
import atlas.integration.Reading;
import atlas.report.Comparison.Cell;
import atlas.report.Comparison.Figure;
import atlas.report.Comparison;
import atlas.report.Trace;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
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
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What a signed-in person can do with a book. Every method checks current grants in the database first, so a
 * revoked grant takes effect on the next request, and a retry with an old key is checked like any other.
 */
public final class BookService {
  /** The sessions and cutoff repeat what the manifest says, so a mix-up is refused and not calculated. */
  public record RunRequest(
      UUID manifestId, LocalDate openingDate, LocalDate closingDate, Instant knowledgeCutoff, long bookRevision) {}

  /** The result is null until the run has been calculated. Owners are by exception ID. */
  public record RunDetail(HistoryEntry run, Result result, Map<String, String> owners, List<Strength> strengths,
      RunManifest manifest, List<RateStore.Replaced> replacedRates) {}

  interface Store {
    UUID run(Connection c, GrantedBook book, long revision) throws SQLException;
  }

  private final Database database;
  private final RunService calculations;

  public BookService(Database database) {
    this.database = database;
    this.calculations = new RunService(database);
  }

  /** Returns false if there is no such book. */
  public boolean grant(String organisation, String book, String subject, BookRole role) {
    InvalidInputException.requireText(subject, "Subject");
    return database.inTransaction(c -> BookStore.grant(c, organisation, book, subject, role.name()));
  }

  /** Returns false if there was no such grant. */
  public boolean revoke(String organisation, String book, String subject, BookRole role) {
    return database.inTransaction(c -> BookStore.revoke(c, organisation, book, subject, role.name()));
  }

  /** The status is null if the person may not see unpublished runs. */
  public record BookOverview(GrantedBook book, BookStatus status) {
    /** Lower comes first: someone must act, then something is waiting, then the rest. */
    private int place() {
      if (status == null) {
        return 2;
      }
      return status.attention() + status.alerts() > 0 ? 0 : status.missingSessions() + status.waitingImports() > 0 ? 1 : 2;
    }
  }

  /** Imports not calculated yet, sessions with nothing imported, and what the schedule found wrong. */
  public record Waiting(List<LocalDate> missingSessions, List<ImportEntry> imports, List<Incident> incidents) {}

  /** Books that need someone come first. */
  public List<BookOverview> books(String actor) {
    return database.inTransaction(c -> {
      List<BookOverview> books = new ArrayList<>();
      for (GrantedBook book : BookStore.books(c, actor)) {
        books.add(new BookOverview(book, allows(book, Action.READ) ? BookStore.status(c, book.id()) : null));
      }
      books.sort(Comparator.comparingInt(BookOverview::place)); // Stable, so names stay in order.
      return books;
    });
  }

  public Waiting waiting(String actor, UUID bookId) {
    return database.inTransaction(c -> {
      GrantedBook book = find(c, actor, bookId);
      return allows(book, Action.READ)
          ? new Waiting(BookStore.missingSessions(c, bookId), BookStore.waiting(c, bookId),
              ScheduleStore.open(c, bookId))
          : new Waiting(List.of(), List.of(), List.of());
    });
  }

  public ImportEntry importOf(String actor, UUID bookId, UUID manifestId) {
    return database.inTransaction(c -> {
      if (!allows(find(c, actor, bookId), Action.READ)) {
        throw notFound();
      }
      return BookStore.importOf(c, bookId, manifestId).orElseThrow(BookService::notFound);
    });
  }

  /** Checks a set exactly as an import would, and stores nothing. Row problems are part of the answer. */
  public ValidationResult preview(String actor, UUID bookId, SourceFile manifest, Map<String, SourceFile> files) {
    database.inTransaction(c -> authorise(c, actor, bookId, Action.IMPORT)); // Before anything is said about the file.
    requireFromOutside(manifest);
    return check(actor, bookId, manifest, files);
  }

  /** The same for a manifest that Atlas wrote itself. */
  ValidationResult check(String actor, UUID bookId, SourceFile manifest, Map<String, SourceFile> files) {
    GrantedBook book = database.inTransaction(c -> authorise(c, actor, bookId, Action.IMPORT));
    ValidationResult set = judge(bookId, true, manifest, files, new HashMap<>()).set();
    requireSameBook(book, set.manifest());
    if (set.accepted()) { // Otherwise the problems in the files are the better answer.
      database.inTransaction(c -> {
        References.check(c, book.key(), set.manifest());
        return null;
      });
    }
    return set;
  }

  /** Stores a complete, valid set and returns its manifest ID. Nothing is stored if any row is refused. */
  public UUID importSet(
      String actor, UUID bookId, String key, SourceFile manifest, Map<String, SourceFile> files, String reason) {
    if (reason != null) {
      requireProse(reason);
    }
    TreeMap<String, String> digests = new TreeMap<>();
    files.forEach((name, file) -> digests.put(name, file.sha256()));
    String payload = digest(manifest.sha256() + digests + (reason == null ? "" : reason));
    RequestKey request = new RequestKey(bookId, actor, "IMPORT", key);
    Optional<UUID> earlier = database.inTransaction(c -> {
      authorise(c, actor, bookId, Action.IMPORT);
      return earlier(c, request, payload);
    });
    if (earlier.isPresent()) {
      return earlier.get();
    }

    requireFromOutside(manifest);
    HashMap<String, SourceFile> used = new HashMap<>();
    RunManifest set = accepted(judge(bookId, true, manifest, files, used).set());
    return once(request, payload, Action.IMPORT, (c, book, revision) -> {
      requireSameBook(book, set);
      References.check(c, book.key(), set);
      return BookStore.storeManifest(c, book.key(), manifest, used, actor, reason);
    });
  }

  /** Queues a calculation and returns the run ID. The same inputs always return the same run. */
  public UUID submit(String actor, UUID bookId, String key, RunRequest wanted) {
    String payload = digest(wanted.toString());
    RequestKey request = new RequestKey(bookId, actor, "RUN", key);
    record Start(Optional<UUID> earlier, Optional<StoredManifest> manifest) {}
    Start start = database.inTransaction(c -> {
      authorise(c, actor, bookId, Action.RUN);
      return new Start(earlier(c, request, payload), BookStore.manifest(c, bookId, wanted.manifestId()));
    });
    if (start.earlier().isPresent()) {
      return start.earlier().get();
    }
    StoredManifest stored = start.manifest().orElseThrow(
        () -> rejected("UNKNOWN_MANIFEST", "This book has no import with this manifest ID"));
    Judged judged = judge(bookId, false, stored.manifest(), stored.files(), new HashMap<>());
    RunManifest set = accepted(judged.set());
    if (!set.openingSession().equals(wanted.openingDate()) || !set.closingSession().equals(wanted.closingDate())
        || !sameTime(set.knowledgeCutoff(), wanted.knowledgeCutoff())) {
      throw rejected("MANIFEST_MISMATCH", "The dates or knowledge cutoff differ from the imported manifest");
    }
    return once(request, payload, Action.RUN, (c, book, revision) -> {
      requireSameBook(book, set);
      return calculations.accept(c, book.key(), judged, stored, actor, () -> {
        if (revision != wanted.bookRevision()) {
          throw new RefusedException(Kind.CONFLICT, "BOOK_REVISION_STALE",
              "Another run was accepted for this book. Its revision is now " + revision);
        }
      }).run().runId();
    });
  }

  /** The database keeps microseconds, so a cutoff with more digits is shown rounded. */
  private static boolean sameTime(Instant one, Instant other) {
    return Duration.between(one, other).abs().compareTo(Duration.ofNanos(1000)) < 0;
  }

  public List<HistoryEntry> runs(String actor, UUID bookId, RunFilter filter) {
    return database.inTransaction(c -> {
      GrantedBook book = find(c, actor, bookId);
      return allows(book, Action.READ) ? RunStore.runs(c, bookId, filter) : List.of();
    });
  }

  /** The runs whose files hold a reference rate that was changed since. */
  public Set<UUID> withReplacedRates(String actor, UUID bookId) {
    return database.inTransaction(c ->
        allows(find(c, actor, bookId), Action.READ) ? RateStore.replaced(c, bookId).keySet() : Set.of());
  }

  public RunDetail run(String actor, UUID bookId, UUID runId) {
    return database.inTransaction(c -> new RunDetail(
        readable(c, actor, bookId, runId), RunStore.result(c, runId).orElse(null), owners(c, runId),
        SourceStore.strengths(c, runId), SourceStore.manifest(c, runId),
        RateStore.replaced(c, bookId).getOrDefault(runId, List.of())));
  }

  /** The latest assignment of each exception. One that was handed back has none. */
  private static Map<String, String> owners(Connection c, UUID runId) throws SQLException {
    Map<String, String> owners = new HashMap<>();
    for (Note n : InvestigationStore.notes(c, runId)) {
      if (n.kind().equals("ASSIGNMENT")) {
        owners.put(n.exceptionId(), n.assignee());
      }
    }
    return owners;
  }

  /** The stored report for someone to keep. It is recorded who took it. */
  public String export(String actor, UUID bookId, UUID runId) {
    String report = report(actor, bookId, runId);
    database.inTransaction(c -> {
      ReviewStore.recordAccess(c, find(c, actor, bookId).organisationId(), runId, actor, Access.STORED_REPORT);
      return null;
    });
    return report;
  }

  /** The stored report, whatever its outcome. */
  public String report(String actor, UUID bookId, UUID runId) {
    Result result = run(actor, bookId, runId).result();
    if (result == null) {
      throw new RefusedException(Kind.NOT_FOUND, "NOT_CALCULATED", "This run has not been calculated");
    }
    return result.report();
  }

  /** The stored report, only if it holds figures. An invalid run has none, which is not the same as empty. */
  public String figures(String actor, UUID bookId, UUID runId) {
    String report = report(actor, bookId, runId);
    if (Outcome.INVALID.status().equals(run(actor, bookId, runId).run().dataState())) {
      throw new RefusedException(Kind.NOT_FOUND, "NO_FIGURES", "This run's inputs were invalid, so it has no figures");
    }
    return report;
  }

  public List<HistoryEntry> revisions(String actor, UUID bookId, UUID runId) {
    return database.inTransaction(c -> {
      HistoryEntry run = readable(c, actor, bookId, runId);
      return RunStore.revisions(c, bookId, run.closingSession());
    });
  }

  public List<NamedDigest> inputs(String actor, UUID bookId, UUID runId) {
    return database.inTransaction(c -> {
      readable(c, actor, bookId, runId);
      return RunStore.inputDigests(c, runId);
    });
  }

  /** Everything needed to explain a run's figures. */
  public Trace trace(String actor, UUID bookId, UUID runId) {
    figures(actor, bookId, runId);
    Evidence evidence = calculations.evidence(runId);
    return new Trace(evidence.set(), evidence.result());
  }

  /**
   * One row of a run's input, and the row of the export it was made from. Both of the last are null if the file arrived
   * as it is.
   */
  public record SourceRow(BatchManifest file, int line, Map<String, String> values, @Nullable Mapping mapping,
      Reading.@Nullable Row original, List<String> originalColumns) {}

  public SourceRow sourceRow(String actor, UUID bookId, UUID runId, String file, int row) {
    figures(actor, bookId, runId);
    return database.inTransaction(c -> {
      UUID organisation = find(c, actor, bookId).organisationId();
      BatchManifest batch = SourceStore.manifest(c, runId).batches().stream().filter(b -> b.file().equals(file))
          .findFirst().orElseThrow(BookService::notFound);
      BatchRow read = BatchValidator.row(MappingStore.content(c, organisation, batch.sha256()).orElseThrow(), row)
          .orElseThrow(BookService::notFound);
      if (batch.original() == null) {
        return new SourceRow(batch, read.line(), read.values(), null, null, List.of());
      }
      String export = batch.original().sha256();
      String rules = batch.original().mappingSha256();
      int origin = MappingStore.origin(c, bookId, export, rules, batch.sha256(), row)
          .orElseThrow(() -> new IllegalStateException("A mapped file has no lineage"));
      Mapping mapping = Mapping.read(MappingStore.content(c, organisation, rules).orElseThrow());
      SourceFile sent = MappingStore.content(c, organisation, export).orElseThrow();
      return new SourceRow(batch, read.line(), read.values(), mapping, Reading.original(mapping, sent, origin),
          Reading.columns(mapping, sent));
    });
  }

  /** The changes from one run to another for the same closing session. */
  public record Changes(RunDetail before, RunDetail after, ImportEntry beforeImport, ImportEntry afterImport,
      List<Cell> inputs, List<Figure> policy, List<Figure> outputs) {}

  public Changes compare(String actor, UUID bookId, UUID beforeId, UUID afterId) {
    ObjectMapper json = new ObjectMapper();
    RunDetail before = run(actor, bookId, beforeId);
    RunDetail after = run(actor, bookId, afterId);
    if (!before.run().closingSession().equals(after.run().closingSession())) {
      throw rejected("DIFFERENT_SESSIONS", "Only runs for the same closing session can be compared");
    }
    if (before.result() == null || after.result() == null) {
      throw new RefusedException(Kind.NOT_FOUND, "NOT_CALCULATED", "One of these runs has not been calculated");
    }
    ValidationResult old = calculations.parsed(beforeId);
    ValidationResult now = calculations.parsed(afterId);
    try {
      return new Changes(before, after, importBehind(bookId, before.run()),
          importBehind(bookId, after.run()), Comparison.inputs(old, now), Comparison.policy(old, now),
          Comparison.outputs(json.readTree(before.result().report()), json.readTree(after.result().report())));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("A stored report is not JSON", e);
    }
  }

  private ImportEntry importBehind(UUID bookId, HistoryEntry run) {
    return run.manifestId() == null ? null
        : database.inTransaction(c -> BookStore.importOf(c, bookId, run.manifestId())).orElse(null);
  }

  /** What has been said about a run's exceptions, and who could take one on. */
  public record Investigation(List<Note> notes, List<String> assignees) {}

  public Investigation investigation(String actor, UUID bookId, UUID runId) {
    return database.inTransaction(c -> {
      readable(c, actor, bookId, runId);
      return new Investigation(InvestigationStore.notes(c, runId), InvestigationStore.assignees(c, bookId));
    });
  }

  public UUID comment(String actor, UUID bookId, UUID runId, String exceptionId, String key, String text) {
    requireProse(text);
    String payload = digest(runId + " " + exceptionId + " " + text);
    return once(new RequestKey(bookId, actor, "COMMENT", key), payload, Action.RUN, (c, book, revision) -> {
      requireException(c, actor, bookId, runId, exceptionId);
      return InvestigationStore.comment(c, book.organisationId(), runId, exceptionId, actor, text);
    });
  }

  /** The version is the number of notes the person had seen. A null assignee hands the exception back. */
  public UUID assign(String actor, UUID bookId, UUID runId, String exceptionId, String key, String assignee,
      int version) {
    String payload = digest(runId + " " + exceptionId + " " + version + " " + assignee);
    return once(new RequestKey(bookId, actor, "ASSIGN", key), payload, Action.RUN, (c, book, revision) -> {
      requireException(c, actor, bookId, runId, exceptionId);
      if (assignee != null && !InvestigationStore.assignees(c, bookId).contains(assignee)) {
        throw rejected("UNKNOWN_ASSIGNEE", "This person cannot work on this book");
      }
      long now = InvestigationStore.notes(c, runId).stream().filter(n -> n.exceptionId().equals(exceptionId)).count();
      if (now != version) {
        throw new RefusedException(Kind.STALE, "EXCEPTION_CHANGED", "Someone added to this exception first");
      }
      return InvestigationStore.assign(c, book.organisationId(), runId, exceptionId, actor, assignee);
    });
  }

  private static void requireException(Connection c, String actor, UUID bookId, UUID runId, String exceptionId)
      throws SQLException {
    readable(c, actor, bookId, runId);
    Result result = RunStore.result(c, runId).orElseThrow(BookService::notFound);
    try {
      int count = new ObjectMapper().readTree(result.report()).path("exceptions").size();
      if (!exceptionId.matches("x[1-9][0-9]{0,8}") || Integer.parseInt(exceptionId.substring(1)) > count) {
        throw notFound();
      }
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("A stored report is not JSON", e);
    }
  }

  /** A what-if on a finished run. It is stored beside the run and never changes it. */
  public UUID scenario(String actor, UUID bookId, UUID runId, String key, String equityShock, String usdShock) {
    Shocks shocks;
    try {
      shocks = new Shocks(shock(equityShock), shock(usdShock));
    } catch (InvalidInputException e) {
      throw rejected("INVALID_SHOCK", e.getMessage());
    }
    String payload = digest(runId + " " + shocks);
    return once(new RequestKey(bookId, actor, "SCENARIO", key), payload, Action.RUN, (c, book, revision) -> {
      readable(c, actor, bookId, runId);
      ClosingBook close = RunStore.closingBook(c, runId).orElseThrow(
          () -> new RefusedException(Kind.NOT_FOUND, "NO_FIGURES", "This run has no figures to shock"));
      return InvestigationStore.insertScenario(
          c, book.organisationId(), runId, shocks, close.stress(shocks), Build.version(), actor);
    });
  }

  private static BigDecimal shock(String text) {
    InvalidInputException.require(text != null && text.matches("[+-]?[0-9]{1,3}(\\.[0-9]{1,12})?"),
        "A shock must be a decimal fraction, such as -0.20");
    return new BigDecimal(text);
  }

  public Scenario scenario(String actor, UUID bookId, UUID runId, UUID scenarioId) {
    return database.inTransaction(c -> {
      readable(c, actor, bookId, runId);
      return InvestigationStore.scenario(c, runId, scenarioId).orElseThrow(BookService::notFound);
    });
  }

  static void requireProse(String text) {
    InvalidInputException.require(text != null && !text.isBlank() && text.length() <= 4000
        && text.chars().noneMatch(ch -> Character.isISOControl(ch) && ch != '\n' && ch != '\t')
        && StandardCharsets.UTF_8.newEncoder().canEncode(text), "Text must have 1 to 4000 ordinary characters");
  }

  /** Does the work and records its receipt in one transaction, or returns what the same request did before. */
  UUID once(RequestKey request, String payload, Action action, Store work) {
    return database.inTransaction(c -> {
      GrantedBook book = authorise(c, request.actor(), request.bookId(), action);
      long revision = BookStore.lock(c, request.bookId());
      // Looked up again under the lock: an identical request may have finished in the meantime.
      Optional<UUID> earlier = earlier(c, request, payload);
      if (earlier.isPresent()) {
        return earlier.get();
      }
      UUID result = work.run(c, book, revision);
      BookStore.insertReceipt(c, book.organisationId(), request, new Receipt(payload, result));
      return result;
    });
  }

  static Optional<UUID> earlier(Connection c, RequestKey request, String payload) throws SQLException {
    Optional<Receipt> receipt = BookStore.receipt(c, request);
    if (receipt.isPresent() && !receipt.get().payloadDigest().equals(payload)) {
      throw new RefusedException(Kind.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
          "This Idempotency-Key was already used for a different request");
    }
    return receipt.map(Receipt::resultId);
  }

  private static void requireFromOutside(SourceFile manifest) {
    try {
      BatchValidator.requireFromOutside(manifest);
    } catch (InvalidInputException e) {
      throw rejected("INVALID_MANIFEST", e.getMessage());
    }
  }

  /** Refuses a set with a file the manifest does not mention. Used receives the files that it does. */
  Judged judge(UUID bookId, boolean arriving, SourceFile manifest, Map<String, SourceFile> files,
      HashMap<String, SourceFile> used) {
    Judged judged;
    try {
      judged = calculations.judge(bookId, manifest, InputFiles.recording(InputFiles.of(files), used), arriving);
    } catch (InvalidInputException e) {
      throw rejected("INVALID_MANIFEST", e.getMessage());
    }
    if (!used.keySet().containsAll(files.keySet())) {
      throw rejected("UNEXPECTED_FILE", "The manifest does not name every uploaded file");
    }
    return judged;
  }

  static RunManifest accepted(ValidationResult set) {
    if (!set.accepted()) {
      throw new RefusedException(Kind.REJECTED, set.problems().getFirst().code().name(),
          set.problems().getFirst().message(), set.problems());
    }
    return set.manifest();
  }

  private static void requireSameBook(GrantedBook book, RunManifest set) {
    if (!book.organisation().equals(set.organisation()) || !book.name().equals(set.book())) {
      throw rejected("WRONG_BOOK", "The manifest is for a different book");
    }
  }

  static RefusedException rejected(String code, String message) {
    return new RefusedException(Kind.REJECTED, code, message);
  }

  static HistoryEntry readable(Connection c, String actor, UUID bookId, UUID runId) throws SQLException {
    if (!allows(find(c, actor, bookId), Action.READ)) {
      throw notFound();
    }
    return RunStore.run(c, bookId, runId).orElseThrow(BookService::notFound);
  }

  static GrantedBook authorise(Connection c, String actor, UUID bookId, Action action) throws SQLException {
    GrantedBook book = find(c, actor, bookId);
    if (!allows(book, action)) {
      throw new RefusedException(Kind.FORBIDDEN, "ROLE_REQUIRED", "Your roles on this book do not allow this");
    }
    return book;
  }

  /** A book without a grant looks the same as one that does not exist. */
  static GrantedBook find(Connection c, String actor, UUID bookId) throws SQLException {
    return BookStore.books(c, actor).stream().filter(b -> b.id().equals(bookId)).findFirst()
        .orElseThrow(BookService::notFound);
  }

  static boolean allows(GrantedBook book, Action action) {
    return book.roles().stream().anyMatch(r -> BookRole.valueOf(r).allows(action));
  }

  static RefusedException notFound() {
    return new RefusedException(Kind.NOT_FOUND, "NOT_FOUND", "There is no such book or run");
  }

  static String digest(String text) {
    return SourceFile.of(text.getBytes(StandardCharsets.UTF_8)).sha256();
  }
}
