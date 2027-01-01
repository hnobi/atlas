package atlas.application;

import static atlas.application.BookService.authorise;
import static atlas.application.BookService.rejected;
import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import atlas.adapters.BookStore;
import atlas.adapters.BookStore.GrantedBook;
import atlas.adapters.Database;
import atlas.adapters.InstrumentStore;
import atlas.adapters.MappingStore;
import atlas.adapters.MappingStore.Entry;
import atlas.adapters.ReferenceStore;
import atlas.adapters.SourceStore;
import atlas.application.BookRole.Action;
import atlas.application.RefusedException.Kind;
import atlas.application.WorkspaceService.ReadExport;
import atlas.domain.InvalidInputException;
import atlas.domain.TradingCalendar;
import atlas.ingestion.Independence;
import atlas.ingestion.Limits;
import atlas.ingestion.SourceDeclaration;
import atlas.ingestion.SourceFile;
import atlas.integration.Mapping;
import atlas.integration.Reading;
import atlas.integration.Reading.Context;
import atlas.integration.Sample;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Registers how to read the exports of a source. One person writes a mapping and another activates it. On the command
 * line both are names that somebody typed. On the page they are the people who signed in, and the second one shows that
 * the mapping reads a sample.
 */
public final class MappingService {
  static final int SAVED_A_DAY = 100;

  /** May change is false for somebody who does not operate every book that the mappings are for. */
  public record Listing(List<Entry> entries, List<SourceDeclaration> sources, boolean mayChange) {}

  public record Stored(Entry entry, String definition, boolean mayChange) {}

  /** The problem is what keeps the mapping from being used at all. Without one the export was read. */
  public record Tested(Sample sample, @Nullable String problem, @Nullable ReadExport read) {}

  private final Database database;

  public MappingService(Database database) {
    this.database = database;
  }

  /** Reads a mapping file without storing it. */
  public static Mapping read(Path path) {
    return read(SourceFile.read(path));
  }

  private static Mapping read(SourceFile file) {
    Limits.requireSettings(file);
    return Mapping.read(file);
  }

  /** The same file again changes nothing. A new version is not used until somebody activates it. */
  public void register(String organisation, Path path, String person) {
    SourceFile file = SourceFile.read(path);
    Mapping mapping = read(file);
    String by = requireText(person, "Person");
    database.inTransaction(c -> {
      UUID id = SourceService.organisation(c, organisation);
      MappingStore.lock(c, id);
      store(c, id, mapping, file, by);
      return null;
    });
  }

  private static void store(Connection c, UUID id, Mapping mapping, SourceFile file, String by) throws SQLException {
    SourceStore.Latest source = SourceStore.latest(c, id).stream()
        .filter(s -> s.declaration().name().equalsIgnoreCase(mapping.source())).findFirst()
        .orElseThrow(() -> new InvalidInputException("The source of this mapping is not registered"));
    require(source.declaration().roles().contains(mapping.role()),
        "This source is not registered for the role of this mapping");
    List<Entry> same = MappingStore.all(c, id).stream()
        .filter(e -> e.mapping().name().equals(mapping.name())).toList();
    // Otherwise activating one would end the other.
    require(same.stream().allMatch(e -> e.mapping().role() == mapping.role()
        && e.mapping().source().equalsIgnoreCase(mapping.source())), "This name belongs to a mapping of another source or role");
    for (Entry e : same) {
      if (e.mapping().version().equals(mapping.version())) {
        require(e.sha256().equals(file.sha256()),
            "This version is registered with different content. Give the change a new version");
        return;
      }
    }
    MappingStore.insert(c, id, mapping, file, by);
  }

  /** Evidence says which authorised sample was examined and where its fields, zone, basis, signs and fees are noted. */
  public void activate(String organisation, String name, String version, String evidence, String person) {
    requireText(evidence, "Evidence");
    requireText(person, "Person");
    database.inTransaction(c -> {
      UUID id = SourceService.organisation(c, organisation);
      MappingStore.lock(c, id);
      Entry entry = MappingStore.all(c, id).stream()
          .filter(e -> e.mapping().name().equals(name) && e.mapping().version().equals(version)).findFirst()
          .orElseThrow(() -> new InvalidInputException("This version of the mapping is not registered"));
      require(!Independence.key(entry.editedBy()).equals(Independence.key(person)),
          "Somebody else has to activate what this person wrote");
      MappingStore.activate(c, id, entry, person, evidence);
      return null;
    });
  }

  public List<Entry> list(String organisation) {
    return database.inTransaction(c -> MappingStore.all(c, SourceService.organisation(c, organisation)));
  }

  public Listing listing(String actor, UUID bookId) {
    return database.inTransaction(c -> {
      GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
      return new Listing(MappingStore.all(c, book.organisationId()),
          SourceStore.latest(c, book.organisationId()).stream().map(SourceStore.Latest::declaration).toList(),
          BookStore.operatesAll(c, book.organisationId(), actor));
    });
  }

  public Stored stored(String actor, UUID bookId, String name, String version) {
    return database.inTransaction(c -> {
      GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
      Entry entry = entry(c, book, name, version);
      SourceFile file = MappingStore.content(c, book.organisationId(), entry.sha256()).orElseThrow();
      return new Stored(entry, new String(file.content(), StandardCharsets.UTF_8),
          BookStore.operatesAll(c, book.organisationId(), actor));
    });
  }

  /** Reads an export with a mapping that may not be finished. Stores neither. */
  public Tested test(String actor, UUID bookId, SourceFile definition, SourceFile export) {
    Context context = database.inTransaction(c -> context(c, authorise(c, actor, bookId, Action.IMPORT)));
    Limits.requireSettings(definition);
    Sample sample = Sample.of(definition, export);
    try {
      Mapping mapping = Mapping.read(definition);
      return new Tested(sample, null, new ReadExport(mapping, Reading.of(mapping, export, context)));
    } catch (InvalidInputException e) {
      return new Tested(sample, e.getMessage(), null);
    }
  }

  /** Saves a version that nobody uses yet. The same one again changes nothing. */
  public Entry save(String actor, UUID bookId, SourceFile definition) {
    Mapping mapping = read(definition);
    return database.inTransaction(c -> {
      GrantedBook book = change(c, actor, bookId);
      boolean taken = false;
      for (Entry e : MappingStore.all(c, book.organisationId())) {
        if (e.mapping().label().equals(mapping.label())) {
          if (e.sha256().equals(definition.sha256())) {
            return e;
          }
          taken = true;
        }
      }
      if (taken) {
        throw new RefusedException(Kind.CONFLICT, "VERSION_TAKEN",
            "Somebody has saved this version in the meantime. Look at theirs before you save yours as the next one");
      }
      if (MappingStore.savedSince(c, book.organisationId(), actor, Instant.now().minus(Duration.ofDays(1))) >= SAVED_A_DAY) {
        throw new RefusedException(Kind.TOO_MANY, "TOO_MANY_VERSIONS",
            "One person may save at most " + SAVED_A_DAY + " versions within 24 hours");
      }
      store(c, book.organisationId(), mapping, definition, actor);
      return entry(c, book, mapping.name(), mapping.version());
    });
  }

  /**
   * Uses this version from now on, if it reads every row of the sample. Replaces is the version that the person saw in
   * use, or null if there was none. The sample is not stored, but its checksum becomes part of the evidence.
   */
  public Entry activate(String actor, UUID bookId, String name, String version, @Nullable String replaces,
      String sampleName, SourceFile sample, String evidence) {
    BookService.requireProse(evidence);
    Stored stored = stored(actor, bookId, name, version);
    Context context = database.inTransaction(c -> context(c, change(c, actor, bookId)));
    String proof = evidence.strip() + "\nTested with " + sampleName + ", SHA-256 " + sample.sha256() + ", "
        + rowsRead(stored.entry().mapping(), sample, context) + " rows, none rejected.";
    return database.inTransaction(c -> {
      GrantedBook book = change(c, actor, bookId);
      Entry entry = entry(c, book, name, version);
      if (Independence.key(entry.editedBy()).equals(Independence.key(actor))) {
        throw new RefusedException(Kind.FORBIDDEN, "SAME_PERSON", "Somebody else has to activate what you wrote");
      }
      if (entry.active() && actor.equals(entry.activatedBy())) {
        return entry; // The answer to the first request was lost.
      }
      String used = MappingStore.all(c, book.organisationId()).stream()
          .filter(e -> e.active() && e.mapping().name().equals(name)).map(e -> e.mapping().version()).findFirst().orElse(null);
      if (!Objects.equals(used, replaces)) {
        throw new RefusedException(Kind.STALE, "MAPPING_CHANGED", "Another version has been activated since you looked");
      }
      MappingStore.activate(c, book.organisationId(), entry, actor, proof);
      return entry(c, book, name, version);
    });
  }

  private static int rowsRead(Mapping mapping, SourceFile sample, Context context) {
    Reading reading;
    try {
      reading = Reading.of(mapping, sample, context);
    } catch (InvalidInputException e) {
      throw rejected("TEST_FAILED", e.getMessage());
    }
    if (!reading.rejected().isEmpty()) {
      throw rejected("TEST_FAILED", "The mapping could not read " + reading.rejected().size() + " of "
          + reading.dataRows() + " rows of this sample");
    }
    if (reading.origins().isEmpty()) {
      throw rejected("TEST_FAILED", "This sample has no rows, so it shows nothing about the mapping");
    }
    return reading.dataRows();
  }

  /** A sample belongs to no session, so each row is judged by its own date. */
  private static Context context(Connection c, GrantedBook book) throws SQLException {
    UUID organisation = book.organisationId();
    return new Context(InstrumentStore.confirmed(c, organisation, InstrumentStore.latestConfirmation(c, organisation)),
        null, ReferenceStore.latestCalendar(c, book.id()).map(TradingCalendar::zone).orElse(ZoneOffset.UTC));
  }

  /** A mapping is for every book of the organisation, so a role on one of them is not enough to change it. */
  private static GrantedBook change(Connection c, String actor, UUID bookId) throws SQLException {
    GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
    MappingStore.lock(c, book.organisationId());
    if (!BookStore.operatesAll(c, book.organisationId(), actor)) {
      throw new RefusedException(Kind.FORBIDDEN, "ALL_BOOKS_REQUIRED", "A mapping is for every book of the organisation, "
          + "so changing it needs the Operations role on all of them");
    }
    return book;
  }

  private static Entry entry(Connection c, GrantedBook book, String name, String version) throws SQLException {
    return MappingStore.all(c, book.organisationId()).stream()
        .filter(e -> e.mapping().name().equals(name) && e.mapping().version().equals(version)).findFirst()
        .orElseThrow(() -> new RefusedException(Kind.NOT_FOUND, "NOT_FOUND", "There is no such version of a mapping"));
  }
}
