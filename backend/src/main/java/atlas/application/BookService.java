package atlas.application;

import atlas.adapters.BookStore;
import atlas.adapters.BookStore.BookStatus;
import atlas.adapters.BookStore.GrantedBook;
import atlas.adapters.BookStore.ImportEntry;
import atlas.adapters.BookStore.Receipt;
import atlas.adapters.BookStore.RequestKey;
import atlas.adapters.BookStore.StoredManifest;
import atlas.adapters.Database;
import atlas.adapters.RunStore;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.NamedDigest;
import atlas.adapters.RunStore.Result;
import atlas.adapters.RunStore.RunFilter;
import atlas.application.BookRole.Action;
import atlas.application.RefusedException.Kind;
import atlas.domain.InvalidInputException;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.InputFiles;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * What a signed-in person can do with a book. Every method checks current grants in the database first, so a
 * revoked grant takes effect on the next request, and a retry with an old key is checked like any other.
 */
public final class BookService {
  /** The sessions and cutoff repeat what the manifest says, so a mix-up is refused and not calculated. */
  public record RunRequest(
      UUID manifestId, LocalDate openingDate, LocalDate closingDate, Instant knowledgeCutoff, long bookRevision) {}

  /** The result is null until the run has been calculated. */
  public record RunDetail(HistoryEntry run, Result result) {}

  private interface Store {
    UUID run(Connection c, GrantedBook book, long revision) throws SQLException;
  }

  private final Database database;

  public BookService(Database database) {
    this.database = database;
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
      return status.attention() > 0 ? 0 : status.missingSessions() + status.waitingImports() > 0 ? 1 : 2;
    }
  }

  /** Imports not calculated yet, and sessions with nothing imported. */
  public record Waiting(List<LocalDate> missingSessions, List<ImportEntry> imports) {}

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
          ? new Waiting(BookStore.missingSessions(c, bookId), BookStore.waiting(c, bookId))
          : new Waiting(List.of(), List.of());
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
    GrantedBook book = database.inTransaction(c -> authorise(c, actor, bookId, Action.IMPORT));
    ValidationResult set = validate(manifest, files, new HashMap<>());
    requireSameBook(book, set.manifest());
    return set;
  }

  /** Stores a complete, valid set and returns its manifest ID. Nothing is stored if any row is refused. */
  public UUID importSet(
      String actor, UUID bookId, String key, SourceFile manifest, Map<String, SourceFile> files) {
    TreeMap<String, String> digests = new TreeMap<>();
    files.forEach((name, file) -> digests.put(name, file.sha256()));
    String payload = digest(manifest.sha256() + digests);
    RequestKey request = new RequestKey(bookId, actor, "IMPORT", key);
    Optional<UUID> earlier = database.inTransaction(c -> {
      authorise(c, actor, bookId, Action.IMPORT);
      return earlier(c, request, payload);
    });
    if (earlier.isPresent()) {
      return earlier.get();
    }

    HashMap<String, SourceFile> used = new HashMap<>();
    RunManifest set = accepted(validate(manifest, files, used));
    return once(request, payload, Action.IMPORT, (c, book, revision) -> {
      requireSameBook(book, set);
      return BookStore.storeManifest(c, book.key(), manifest, used, actor);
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
    RunManifest set = accepted(validate(stored.manifest(), stored.files(), new HashMap<>()));
    if (!set.openingSession().equals(wanted.openingDate()) || !set.closingSession().equals(wanted.closingDate())
        || !set.knowledgeCutoff().equals(wanted.knowledgeCutoff())) {
      throw rejected("MANIFEST_MISMATCH", "The dates or knowledge cutoff differ from the imported manifest");
    }
    return once(request, payload, Action.RUN, (c, book, revision) -> {
      requireSameBook(book, set);
      return RunService.accept(c, book.key(), set, stored.manifest(), stored.files(), actor, () -> {
        if (revision != wanted.bookRevision()) {
          throw new RefusedException(Kind.CONFLICT, "BOOK_REVISION_STALE",
              "Another run was accepted for this book. Its revision is now " + revision);
        }
      }).run().runId();
    });
  }

  public List<HistoryEntry> runs(String actor, UUID bookId, RunFilter filter) {
    return database.inTransaction(c -> {
      GrantedBook book = find(c, actor, bookId);
      return allows(book, Action.READ) ? RunStore.runs(c, bookId, filter) : List.of();
    });
  }

  public RunDetail run(String actor, UUID bookId, UUID runId) {
    return database.inTransaction(c -> new RunDetail(
        readable(c, actor, bookId, runId), RunStore.result(c, runId).orElse(null)));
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
      return RunStore.revisions(c, bookId, run.openingSession(), run.closingSession());
    });
  }

  public List<NamedDigest> inputs(String actor, UUID bookId, UUID runId) {
    return database.inTransaction(c -> {
      readable(c, actor, bookId, runId);
      return RunStore.inputDigests(c, runId);
    });
  }

  /** Does the work and records its receipt in one transaction, or returns what the same request did before. */
  private UUID once(RequestKey request, String payload, Action action, Store work) {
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

  private static Optional<UUID> earlier(Connection c, RequestKey request, String payload) throws SQLException {
    Optional<Receipt> receipt = BookStore.receipt(c, request);
    if (receipt.isPresent() && !receipt.get().payloadDigest().equals(payload)) {
      throw new RefusedException(Kind.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
          "This Idempotency-Key was already used for a different request");
    }
    return receipt.map(Receipt::resultId);
  }

  /** Refuses a set with a file the manifest does not mention. Used receives the files that it does. */
  private static ValidationResult validate(
      SourceFile manifest, Map<String, SourceFile> files, HashMap<String, SourceFile> used) {
    ValidationResult set;
    try {
      set = BatchValidator.validate(manifest, InputFiles.recording(InputFiles.of(files), used));
    } catch (InvalidInputException e) {
      throw rejected("INVALID_MANIFEST", e.getMessage());
    }
    if (!used.keySet().containsAll(files.keySet())) {
      throw rejected("UNEXPECTED_FILE", "The manifest does not name every uploaded file");
    }
    return set;
  }

  private static RunManifest accepted(ValidationResult set) {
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

  private static RefusedException rejected(String code, String message) {
    return new RefusedException(Kind.REJECTED, code, message);
  }

  private static HistoryEntry readable(Connection c, String actor, UUID bookId, UUID runId) throws SQLException {
    if (!allows(find(c, actor, bookId), Action.READ)) {
      throw notFound();
    }
    return RunStore.run(c, bookId, runId).orElseThrow(BookService::notFound);
  }

  private static GrantedBook authorise(Connection c, String actor, UUID bookId, Action action) throws SQLException {
    GrantedBook book = find(c, actor, bookId);
    if (!allows(book, action)) {
      throw new RefusedException(Kind.FORBIDDEN, "ROLE_REQUIRED", "Your roles on this book do not allow this");
    }
    return book;
  }

  /** A book without a grant looks the same as one that does not exist. */
  private static GrantedBook find(Connection c, String actor, UUID bookId) throws SQLException {
    return BookStore.books(c, actor).stream().filter(b -> b.id().equals(bookId)).findFirst()
        .orElseThrow(BookService::notFound);
  }

  private static boolean allows(GrantedBook book, Action action) {
    return book.roles().stream().anyMatch(r -> BookRole.valueOf(r).allows(action));
  }

  private static RefusedException notFound() {
    return new RefusedException(Kind.NOT_FOUND, "NOT_FOUND", "There is no such book or run");
  }

  private static String digest(String text) {
    return SourceFile.of(text.getBytes(StandardCharsets.UTF_8)).sha256();
  }
}
