package atlas.application;

import static atlas.application.BookService.authorise;
import static atlas.application.BookService.digest;
import static atlas.application.BookService.rejected;
import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import atlas.adapters.BookStore;
import atlas.adapters.BookStore.GrantedBook;
import atlas.adapters.BookStore.RequestKey;
import atlas.adapters.Database;
import atlas.adapters.InstrumentStore;
import atlas.adapters.MappingStore;
import atlas.adapters.MappingStore.Entry;
import atlas.adapters.ReferenceStore;
import atlas.adapters.ReferenceStore.Kind;
import atlas.adapters.ReferenceStore.Reference;
import atlas.adapters.SourceStore;
import atlas.adapters.WorkspaceStore;
import atlas.adapters.WorkspaceStore.Declaration;
import atlas.adapters.WorkspaceStore.Open;
import atlas.adapters.WorkspaceStore.Uploaded;
import atlas.adapters.WorkspaceStore.Used;
import atlas.adapters.WorkspaceStore.Workspace;
import atlas.application.BookRole.Action;
import atlas.domain.Securities;
import atlas.domain.TradingCalendar;
import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.Limits;
import atlas.ingestion.Mandate;
import atlas.ingestion.Role;
import atlas.ingestion.Rules;
import atlas.ingestion.RunManifest;
import atlas.ingestion.Slot;
import atlas.ingestion.SourceDeclaration;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.integration.Mapping;
import atlas.integration.Reading;
import atlas.integration.Reading.Context;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Collects the files of one session, one at a time, until they can be imported together. What a source states about a
 * file is typed by a person, and may be nothing. Atlas never fills it in from what it read, because that comparison would always pass.
 */
public final class WorkspaceService {
  /** One person's uploads in all books within a day. They are kept for ever, also when they are not used. */
  static final int FILES_A_DAY = 500;
  static final long BYTES_A_DAY = 500L * 1024 * 1024;
  private static final int MAX_NAME = 200;

  /** The sessions being collected, and the one that comes next, if the calendar has it. */
  public record Overview(@Nullable LocalDate next, List<Open> open) {}

  public record Place(Slot slot, @Nullable Used used) {}

  /** The version goes back with every change. It is ready once each place has a file that could be read, its source and
   * somebody who says that it is complete. */
  public record Detail(LocalDate opening, LocalDate closing, String version, boolean ready, boolean checked,
      List<Place> places, List<SourceDeclaration> sources, List<Mapping> mappings) {}

  /** Slot and mapping are null if Atlas should find out. Replaces names the file that is there now. */
  public record Upload(String name, SourceFile file, @Nullable Slot slot, @Nullable UUID replaces,
      @Nullable String producingSystem, @Nullable Instant exportedAt, @Nullable String mapping) {}

  /** The origins are the rows of the exports that the rows of each file were made from, if it was made from one. */
  public record Checked(String version, ValidationResult set, Map<String, List<Integer>> origins) {}

  public record ReadExport(Mapping mapping, Reading reading) {}

  /** As of is the last confirmation of an instrument that the reading knew. */
  private record Mapped(Entry entry, Reading reading, long asOf) {}

  private record Session(LocalDate opening, LocalDate closing, ZoneId zone, List<Slot> slots) {}

  private record Draft(Workspace workspace, SourceFile manifest, Map<String, SourceFile> files) {}

  private final Database database;
  private final BookService books;

  public WorkspaceService(Database database, BookService books) {
    this.database = database;
    this.books = books;
  }

  public Overview overview(String actor, UUID bookId) {
    return database.inTransaction(c -> {
      authorise(c, actor, bookId, Action.IMPORT);
      List<LocalDate> missing = BookStore.missingSessions(c, bookId);
      Optional<TradingCalendar> calendar = ReferenceStore.latestCalendar(c, bookId);
      LocalDate next = !missing.isEmpty() ? missing.getFirst()
          : WorkspaceStore.latestSession(c, bookId).flatMap(d -> calendar.flatMap(k -> k.after(d))).orElse(null);
      return new Overview(next, WorkspaceStore.all(c, bookId));
    });
  }

  /** A session nobody has started looks like one without files. */
  public Detail detail(String actor, UUID bookId, LocalDate closing) {
    return database.inTransaction(c -> detail(c, authorise(c, actor, bookId, Action.IMPORT), closing));
  }

  /** Stores one file and puts it in its place. Returns its ID. The same content in the same place changes nothing. */
  public UUID upload(String actor, UUID bookId, LocalDate closing, String key, Upload upload) {
    String name = upload.name();
    requireText(name, "File name");
    require(name.length() <= MAX_NAME, "A file name may have at most " + MAX_NAME + " characters");
    Declaration stated = checked(new Declaration(upload.producingSystem(), null, upload.exportedAt(), null, false, null));
    String payload = digest(closing + " " + upload.file().sha256() + " " + name + " " + upload.slot() + " "
        + upload.replaces() + " " + stated + (upload.mapping() == null ? "" : " " + upload.mapping()));
    return books.once(new RequestKey(bookId, actor, "UPLOAD", key), payload, Action.IMPORT, (c, book, revision) -> {
      Session session = session(c, bookId, closing);
      Mapped mapped = mapped(c, book, session, upload);
      Slot slot = place(mapped == null ? upload.file() : mapped.reading().result(),
          mapped == null || upload.slot() != null ? upload.slot() : only(mapped.entry().mapping().role(), session), session);
      Workspace workspace = WorkspaceStore.open(c, bookId, closing).orElse(null);
      List<Used> files = workspace == null ? List.of() : workspace.files();
      Used there = files.stream().filter(u -> u.slot().equals(slot)).findFirst().orElse(null);
      if (there != null && there.file().sha256().equals(upload.file().sha256())
          && Objects.equals(there.read() == null ? null : there.read().mapping(),
              mapped == null ? null : mapped.entry().mapping().label())) {
        return there.file().id(); // It can be read again where it is.
      }
      if (!Objects.equals(there == null ? null : there.file().id(), upload.replaces())) {
        throw new RefusedException(RefusedException.Kind.CONFLICT, "PLACE_TAKEN", there == null
            ? "The file to replace is not there any more" : "There is a file for " + text(slot) + " already");
      }
      long others = files.stream().filter(u -> u != there).mapToLong(u -> u.file().size()).sum();
      if (others + upload.file().content().length > Limits.MAX_SET_BYTES) {
        throw rejected("SESSION_TOO_LARGE", "The files of one session may have at most 64 MB together");
      }
      Instant now = now();
      requireWithinLimits(WorkspaceStore.uploaded(c, actor, now.minus(Duration.ofDays(1))), upload.file());
      UUID id = workspace == null ? WorkspaceStore.create(c, book.key(), closing) : workspace.id();
      UUID file = WorkspaceStore.store(c, book.key(), upload.file(), name, actor, now);
      if (there != null) {
        WorkspaceStore.remove(c, there.file().id());
      }
      if (mapped != null) {
        MappingStore.record(c, book.key(), file, mapped.entry(), mapped.reading(), mapped.asOf());
      }
      WorkspaceStore.use(c, book.key(), id, slot, file, mapped == null ? stated : new Declaration(
          mapped.entry().mapping().source(), null, stated.exportedAt(), null, false, null));
      WorkspaceStore.changed(c, id);
      return file;
    });
  }

  /**
   * Records what the source states about a file. If it does not say that the file is complete, the person may confirm
   * it. Whoever did so first stays named while others correct the rest.
   */
  public Detail declare(String actor, UUID bookId, LocalDate closing, UUID file, String version,
      Declaration declaration, boolean confirmed) {
    Declaration d = checked(declaration);
    require(!confirmed || !d.complete(), "Either the source states that a file is complete, or a person confirms it");
    return change(actor, bookId, closing, version, file, (c, used) -> {
      require(used.read() == null || used.read().source().equalsIgnoreCase(d.producingSystem()),
          "This file was read as an export of " + (used.read() == null ? "" : used.read().source())
              + ". Take it out if it comes from elsewhere");
      String before = used.declaration().completeConfirmedBy();
      String by = !confirmed ? null : before == null ? actor : before;
      WorkspaceStore.declare(c, file, new Declaration(
          d.producingSystem(), d.exportId(), d.exportedAt(), d.rowCount(), d.complete(), by));
    });
  }

  /** Takes a file out of the session. It stays stored, because it arrived. */
  public Detail remove(String actor, UUID bookId, LocalDate closing, UUID file, String version) {
    return change(actor, bookId, closing, version, file, (c, used) -> WorkspaceStore.remove(c, file));
  }

  /** How Atlas reads an export in another layout, row by row. */
  public ReadExport reading(String actor, UUID bookId, LocalDate closing, UUID file) {
    record Stored(Mapping mapping, SourceFile export, Context context) {}
    Stored stored = database.inTransaction(c -> {
      GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
      Used used = WorkspaceStore.open(c, bookId, closing).stream().flatMap(w -> w.files().stream())
          .filter(u -> u.file().id().equals(file) && u.read() != null).findFirst().orElseThrow(
              () -> new RefusedException(RefusedException.Kind.NOT_FOUND, "NOT_FOUND",
                  "This session has no such file in another layout"));
      return new Stored(
          Mapping.read(MappingStore.content(c, book.organisationId(), used.read().mappingSha256()).orElseThrow()),
          MappingStore.content(c, book.organisationId(), used.file().sha256()).orElseThrow(),
          context(c, book, session(c, bookId, closing), used.read().instrumentsAsOf()));
    });
    return new ReadExport(stored.mapping(), Reading.of(stored.mapping(), stored.export(), stored.context()));
  }

  /**
   * Reads a stored export once more, with the mapping and the instruments of today. It arrived when it did, and what
   * its source states about it stays.
   */
  public Detail readAgain(String actor, UUID bookId, LocalDate closing, UUID file, String version) {
    return change(actor, bookId, closing, version, file, (c, used) -> {
      GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
      if (used.read() == null) {
        throw rejected("NOT_MAPPED", "This file has the columns of Atlas, so there is nothing to read again");
      }
      String label = used.read().mapping();
      Entry entry = active(c, book).stream()
          .filter(e -> e.mapping().name().equals(label.substring(0, label.lastIndexOf('/')))).findFirst().orElseThrow();
      SourceFile export = MappingStore.content(c, book.organisationId(), used.file().sha256()).orElseThrow();
      Session session = session(c, bookId, closing);
      Mapped mapped = read(c, book, session, entry, export);
      place(mapped.reading().result(), used.slot(), session);
      MappingStore.record(c, book.key(), file, entry, mapped.reading(), mapped.asOf());
    });
  }

  /**
   * Judges the files as an import would. The moment of the check becomes the knowledge cutoff, and only what was
   * checked can be confirmed.
   */
  public Checked check(String actor, UUID bookId, LocalDate closing, String version) {
    Draft draft = database.inTransaction(c -> {
      GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
      BookStore.lock(c, bookId);
      Workspace w = current(c, bookId, closing, version);
      // Another server's clock may be a little ahead, and a file cannot arrive after the cutoff.
      Instant cutoff = w.files().stream().map(u -> u.file().receivedAt()).max(Comparator.naturalOrder())
          .filter(now()::isBefore).orElseGet(WorkspaceService::now);
      Draft made = draft(c, book, closing, w, cutoff);
      WorkspaceStore.checked(c, w.id(), cutoff, made.manifest().sha256());
      return new Draft(current(c, bookId, closing, null), made.manifest(), made.files());
    });
    Map<String, List<Integer>> origins = new HashMap<>();
    database.inTransaction(c -> {
      for (Used u : draft.workspace().files()) {
        if (u.read() != null) {
          origins.put(u.slot().fileName(), MappingStore.origins(c, u.file().id()));
        }
      }
      return null;
    });
    return new Checked(
        version(draft.workspace()), books.check(actor, bookId, draft.manifest(), draft.files()), origins);
  }

  /** Imports what was checked and returns the manifest ID. After that the session can be collected again. */
  public UUID confirm(String actor, UUID bookId, LocalDate closing, String key, String version, String reason) {
    if (reason != null) {
      BookService.requireProse(reason);
    }
    RequestKey request = new RequestKey(bookId, actor, "IMPORT", key);
    String payload = digest("workspace " + closing + " " + version + " " + (reason == null ? "" : reason));
    record Start(Optional<UUID> earlier, @Nullable Draft draft) {}
    Start start = database.inTransaction(c -> {
      GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
      Optional<UUID> earlier = BookService.earlier(c, request, payload);
      return new Start(earlier, earlier.isPresent() ? null : checkedDraft(c, book, closing, version));
    });
    if (start.earlier().isPresent()) {
      return start.earlier().get();
    }
    Draft draft = start.draft();
    RunManifest set = BookService.accepted(
        books.judge(bookId, true, draft.manifest(), draft.files(), new HashMap<>()).set());
    return books.once(request, payload, Action.IMPORT, (c, book, revision) -> {
      Draft now = checkedDraft(c, book, closing, version); // Nothing changed while the files were being judged.
      References.check(c, book.key(), set);
      UUID manifest = BookStore.storeManifest(c, book.key(), now.manifest(), now.files(), actor, reason);
      WorkspaceStore.confirmed(c, now.workspace().id(), manifest);
      return manifest;
    });
  }

  private interface Change {
    void apply(Connection c, Used file) throws SQLException;
  }

  private Detail change(String actor, UUID bookId, LocalDate closing, String version, UUID file, Change change) {
    return database.inTransaction(c -> {
      GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
      BookStore.lock(c, bookId);
      Workspace w = current(c, bookId, closing, version);
      change.apply(c, w.files().stream().filter(u -> u.file().id().equals(file)).findFirst().orElseThrow(
          () -> new RefusedException(RefusedException.Kind.NOT_FOUND, "NOT_FOUND", "This session has no such file")));
      WorkspaceStore.changed(c, w.id());
      return detail(c, book, closing);
    });
  }

  private static Detail detail(Connection c, GrantedBook book, LocalDate closing) throws SQLException {
    Session session = session(c, book.id(), closing);
    Workspace w = WorkspaceStore.open(c, book.id(), closing).orElse(null);
    Map<Slot, Used> used = new HashMap<>();
    if (w != null) {
      w.files().forEach(u -> used.put(u.slot(), u));
    }
    List<Place> places = new ArrayList<>(session.slots().stream().map(s -> new Place(s, used.remove(s))).toList());
    used.values().forEach(u -> places.add(new Place(u.slot(), u))); // The rules changed, and it has to be taken out.
    return new Detail(session.opening(), closing, w == null ? "new" : version(w),
        used.isEmpty() && places.stream().allMatch(p -> p.used() != null && p.used().isReady()),
        w != null && w.cutoff() != null, places,
        SourceStore.latest(c, book.organisationId()).stream().map(SourceStore.Latest::declaration).toList(),
        active(c, book).stream().map(Entry::mapping).toList());
  }

  private static Session session(Connection c, UUID bookId, LocalDate closing) throws SQLException {
    TradingCalendar calendar = ReferenceStore.latestCalendar(c, bookId).orElseThrow(
        () -> rejected("CALENDAR_NOT_REGISTERED", "An administrator has not registered a calendar for this book"));
    LocalDate opening = calendar.before(closing).filter(d -> calendar.areConsecutive(d, closing)).orElseThrow(
        () -> rejected("NOT_A_SESSION", "The book's calendar has no session on " + closing + " with one before it"));
    return new Session(opening, closing, calendar.zone(), Slot.of(opening, closing,
        policy(c, bookId, closing, now()).mandate().profile() == Mandate.Profile.FULL));
  }

  private static Rules.Policy policy(Connection c, UUID bookId, LocalDate closing, Instant known)
      throws SQLException {
    return ReferenceStore.rules(c, bookId).inForce(closing, known).orElseThrow(
        () -> rejected("POLICY_NOT_REGISTERED", "No registered policy applies to this session"));
  }

  private static List<Entry> active(Connection c, GrantedBook book) throws SQLException {
    return MappingStore.all(c, book.organisationId()).stream().filter(Entry::active).toList();
  }

  /** Null for a file with the canonical columns, which needs no mapping. */
  private static @Nullable Mapped mapped(Connection c, GrantedBook book, Session session, Upload upload) throws SQLException {
    if (upload.mapping() == null && Slot.find(upload.file(), List.of()).knownColumns()) {
      return null;
    }
    List<Entry> fitting = active(c, book).stream()
        .filter(e -> upload.mapping() == null || e.mapping().name().equals(upload.mapping()))
        .filter(e -> e.mapping().fits(upload.file())).toList();
    if (fitting.isEmpty()) {
      throw rejected("UNKNOWN_COLUMNS", "This is not a CSV file with the columns of an Atlas file or of an active mapping");
    }
    List<Entry> ofSource = fitting.stream().filter(e -> upload.producingSystem() == null
        || e.mapping().source().equalsIgnoreCase(upload.producingSystem())).toList();
    if (ofSource.isEmpty()) {
      throw rejected("WRONG_SOURCE", "This file has the columns of an export of "
          + String.join(" or ", fitting.stream().map(e -> e.mapping().source()).distinct().toList())
          + ", and not of the source given");
    }
    if (ofSource.size() > 1) {
      throw rejected("MAPPING_UNCLEAR", "Several mappings fit this file: "
          + String.join(", ", ofSource.stream().map(e -> e.mapping().name()).toList()));
    }
    return read(c, book, session, ofSource.getFirst(), upload.file());
  }

  private static Mapped read(Connection c, GrantedBook book, Session session, Entry entry, SourceFile export)
      throws SQLException {
    long asOf = entry.mapping().identifies() ? InstrumentStore.latestConfirmation(c, book.organisationId()) : 0;
    return new Mapped(entry, Reading.of(entry.mapping(), export, context(c, book, session, asOf)), asOf);
  }

  private static Context context(Connection c, GrantedBook book, Session session, long asOf) throws SQLException {
    return new Context(asOf == 0 ? Securities.NONE : InstrumentStore.confirmed(c, book.organisationId(), asOf),
        session.closing(), session.zone());
  }

  /** If every row was rejected, the file itself says nothing, but its mapping knows the role. Null if it has two days. */
  private static @Nullable Slot only(Role role, Session session) {
    List<Slot> slots = session.slots().stream().filter(s -> s.role() == role).toList();
    return slots.size() == 1 ? slots.getFirst() : null;
  }

  private static Slot place(SourceFile file, @Nullable Slot wanted, Session session) {
    Slot.Found found = Slot.find(file, session.slots());
    if (!found.knownColumns()) {
      throw rejected("UNKNOWN_COLUMNS", "This is not a CSV file with the columns of an Atlas file");
    }
    if (wanted != null && found.slots().contains(wanted)) {
      return wanted;
    }
    if (wanted != null) {
      throw rejected("WRONG_PLACE", "This file is not for " + text(wanted)
          + (found.date() == null ? "" : ". Its first row is dated " + found.date()));
    }
    if (found.slots().isEmpty()) {
      throw rejected("WRONG_SESSION", found.date() == null ? "The policy of this book does not use this file"
          : "The first row is dated " + found.date() + ", and this session does not need such a file for that date");
    }
    if (found.slots().size() > 1) {
      throw rejected("PLACE_UNCLEAR", "Nothing in this file says which of these it is: "
          + String.join(", ", found.slots().stream().map(WorkspaceService::text).toList()));
    }
    return found.slots().getFirst();
  }

  private static String text(Slot slot) {
    return slot.role() + " of " + slot.session();
  }

  private static void requireWithinLimits(Uploaded today, SourceFile file) {
    if (today.files() >= FILES_A_DAY || today.bytes() + file.content().length > BYTES_A_DAY) {
      throw new RefusedException(RefusedException.Kind.TOO_MANY, "TOO_MANY_UPLOADS", "One person may upload at most "
          + FILES_A_DAY + " files and " + BYTES_A_DAY / 1024 / 1024 + " MB within 24 hours");
    }
  }

  private static Declaration checked(Declaration d) {
    if (d.producingSystem() != null) {
      requireText(d.producingSystem(), "Source");
      require(d.producingSystem().length() <= MAX_NAME, "A source may have at most " + MAX_NAME + " characters");
    }
    if (d.exportId() != null) {
      requireText(d.exportId(), "Export ID");
      require(d.exportId().length() <= MAX_NAME, "An export ID may have at most " + MAX_NAME + " characters");
    }
    require(d.rowCount() == null || d.rowCount() >= 0, "A row count must not be negative");
    return d;
  }

  /** The open workspace, which has to be the one the person saw. Pass null for any version. */
  private static Workspace current(Connection c, UUID bookId, LocalDate closing, @Nullable String version)
      throws SQLException {
    Workspace w = WorkspaceStore.open(c, bookId, closing).orElse(null);
    if (w == null || version != null && !version(w).equals(version)) {
      throw stale("The files of this session have changed since you saw them");
    }
    return w;
  }

  private static RefusedException stale(String message) {
    return new RefusedException(RefusedException.Kind.STALE, "SESSION_CHANGED", message);
  }

  private static String version(Workspace w) {
    return w.id() + "-" + w.version();
  }

  private static Draft checkedDraft(Connection c, GrantedBook book, LocalDate closing, String version)
      throws SQLException {
    Workspace w = current(c, book.id(), closing, version);
    if (w.cutoff() == null) {
      throw new RefusedException(RefusedException.Kind.CONFLICT, "NOT_CHECKED", "Check the files of this session first");
    }
    Draft draft = draft(c, book, closing, w, w.cutoff());
    if (!draft.manifest().sha256().equals(w.checkedSha256())) {
      throw stale("The policy, the calendar or Atlas itself has changed since the check");
    }
    return draft;
  }

  /** The files and the manifest that describes them. It depends only on the workspace, the cutoff and the rules. */
  private static Draft draft(Connection c, GrantedBook book, LocalDate closing, Workspace w, Instant cutoff)
      throws SQLException {
    if (!detail(c, book, closing).ready()) {
      throw rejected("SESSION_INCOMPLETE", "A file is missing or could not be read in full, or nobody has said where one "
          + "comes from and that it is complete");
    }
    LocalDate opening = session(c, book.id(), closing).opening();
    Reference calendar = ReferenceStore.all(c, book.id(), Kind.CALENDAR).getLast();
    String policySha256 = policy(c, book.id(), closing, cutoff).sha256();
    SourceFile policy = ReferenceStore.all(c, book.id(), Kind.POLICY).stream().map(Reference::file)
        .filter(f -> f.sha256().equals(policySha256)).findFirst().orElseThrow();
    Map<String, SourceFile> contents = WorkspaceStore.contents(c, w.id());
    Map<String, SourceFile> files = new HashMap<>(Map.of("calendar.json", calendar.file(), "policy.json", policy));
    List<BatchManifest> batches = new ArrayList<>();
    w.files().stream().sorted(Comparator.comparing((Used u) -> u.slot().role()).thenComparing(u -> u.slot().session()))
        .forEach(u -> {
          Declaration d = u.declaration();
          SourceFile content = contents.get(u.canonicalSha256());
          files.put(u.slot().fileName(), content);
          batches.add(new BatchManifest(u.slot().role(), book.organisation(), book.name(), u.slot().session(),
              u.slot().fileName(), d.producingSystem(), d.exportId(), d.exportedAt(), u.file().receivedAt(),
              content.sha256(), d.rowCount(), u.read() == null ? BatchValidator.CANONICAL_MAPPING : u.read().mapping(), d.complete() ? "COMPLETE" : null,
              d.completeConfirmedBy(), u.file().name(),
              BatchValidator.countRows(content), u.read() == null ? null : new BatchManifest.Original(
                  u.file().sha256(), u.read().rowsSent(), u.read().mappingSha256(), u.read().instruments())));
        });
    return new Draft(w, new RunManifest(RunManifest.GENERATED, book.organisation(), book.name(), opening, closing, cutoff, "calendar.json",
        calendar.file().sha256(), "policy.json", policySha256, null, batches).write(), files);
  }

  /** As precise as the database and every other clock here. */
  private static Instant now() {
    return Instant.now().truncatedTo(ChronoUnit.MILLIS);
  }
}
