package atlas.application;

import static atlas.application.BookService.authorise;
import static atlas.application.BookService.rejected;

import atlas.adapters.BookStore;
import atlas.adapters.BookStore.GrantedBook;
import atlas.adapters.Database;
import atlas.adapters.InstrumentStore;
import atlas.adapters.InstrumentStore.Entry;
import atlas.adapters.InstrumentStore.Waiting;
import atlas.adapters.ScheduleStore.Condition;
import atlas.adapters.ScheduleStore.Kind;
import atlas.adapters.ScheduleStore.Schedule;
import atlas.adapters.SourceStore;
import atlas.application.BookRole.Action;
import atlas.domain.Securities;
import atlas.domain.Security;
import atlas.domain.Security.Name;
import atlas.ingestion.Independence;
import atlas.ingestion.Role;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Which names mean the same share. One person proposes an instrument or a change, and another confirms it. Atlas finds
 * instruments by their confirmed names and creates none itself.
 */
public final class InstrumentService {
  static final int PROPOSED_A_DAY = 1000;

  /** The one in use, and a later one that waits for a second person. At least one of them is there. */
  public record Item(@Nullable Entry current, @Nullable Entry proposed) {}

  /** Found is true if somebody has confirmed the instrument since, so the file only has to be read again. */
  public record Unknown(Waiting waiting, boolean found) {}

  public record Overview(List<Item> items, List<Unknown> unknown, List<String> sources, boolean mayChange) {}

  /** The latest version comes first. */
  public record History(List<Entry> versions, boolean mayChange) {}

  private final Database database;

  public InstrumentService(Database database) {
    this.database = database;
  }

  public Overview overview(String actor, UUID bookId) {
    return database.inTransaction(c -> {
      GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
      Map<String, List<Entry>> byCode = new LinkedHashMap<>();
      for (Entry e : InstrumentStore.all(c, book.organisationId(), null)) {
        byCode.computeIfAbsent(e.version().security().id(), k -> new ArrayList<>()).add(e);
      }
      return new Overview(byCode.values().stream().map(InstrumentService::item).toList(),
          unknown(c, book.organisationId(), bookId),
          SourceStore.latest(c, book.organisationId()).stream().map(s -> s.declaration().name()).toList(),
          BookStore.operatesAll(c, book.organisationId(), actor));
    });
  }

  public History history(String actor, UUID bookId, String code) {
    return database.inTransaction(c -> {
      GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
      List<Entry> versions = InstrumentStore.all(c, book.organisationId(), code);
      if (versions.isEmpty()) {
        throw missing();
      }
      return new History(versions, BookStore.operatesAll(c, book.organisationId(), actor));
    });
  }

  /**
   * Proposes a new instrument or the next version of one. Replaces is the latest version that the person saw, or 0 if
   * there was none. The same proposal again changes nothing.
   */
  public Entry propose(String actor, UUID bookId, Security security, int replaces) {
    return database.inTransaction(c -> {
      GrantedBook book = change(c, actor, bookId);
      UUID organisation = book.organisationId();
      List<Entry> versions = InstrumentStore.all(c, organisation, security.id());
      Entry latest = versions.isEmpty() ? null : versions.getFirst();
      if (latest != null && latest.version().security().equals(security)) {
        if (latest.proposedBy().equals(actor)) {
          return latest;
        }
        throw new RefusedException(RefusedException.Kind.CONFLICT, "NOTHING_CHANGED",
            "The latest version says exactly this already");
      }
      if (latest != null && !latest.version().security().id().equals(security.id())) {
        throw new RefusedException(RefusedException.Kind.CONFLICT, "ID_TAKEN",
            "Another instrument has this ID with other capitals");
      }
      if ((latest == null ? 0 : latest.version().number()) != replaces) {
        throw replaces == 0 ? new RefusedException(RefusedException.Kind.CONFLICT, "ID_TAKEN",
            "There is an instrument with this ID. Open it to change it") : stale();
      }
      requireFree(c, organisation, security);
      if (InstrumentStore.proposedSince(c, organisation, actor, Instant.now().minus(Duration.ofDays(1))) >= PROPOSED_A_DAY) {
        throw new RefusedException(RefusedException.Kind.TOO_MANY, "TOO_MANY_PROPOSALS",
            "One person may propose at most " + PROPOSED_A_DAY + " versions within 24 hours");
      }
      InstrumentStore.propose(c, organisation, security, replaces + 1, actor);
      return InstrumentStore.all(c, organisation, security.id()).getFirst();
    });
  }

  /** Uses this version from now on. Only the latest can be confirmed, so nobody agrees to what was proposed anew. */
  public Entry confirm(String actor, UUID bookId, String code, int version, String evidence) {
    BookService.requireProse(evidence);
    return database.inTransaction(c -> {
      GrantedBook book = change(c, actor, bookId);
      List<Entry> versions = InstrumentStore.all(c, book.organisationId(), code);
      if (versions.stream().noneMatch(e -> e.version().number() == version)) {
        throw missing();
      }
      Entry latest = versions.getFirst();
      if (latest.version().number() != version) {
        throw stale();
      }
      if (latest.confirmation() != null) {
        if (latest.confirmation().by().equals(actor)) {
          return latest; // The answer to the first request was lost.
        }
        throw new RefusedException(RefusedException.Kind.CONFLICT, "CONFIRMED", "Somebody has confirmed this version already");
      }
      if (Independence.key(latest.proposedBy()).equals(Independence.key(actor))) {
        throw new RefusedException(RefusedException.Kind.FORBIDDEN, "SAME_PERSON", "Somebody else has to confirm what you proposed");
      }
      requireFree(c, book.organisationId(), latest.version().security());
      InstrumentStore.confirm(c, book.organisationId(), latest, actor, evidence.strip());
      return InstrumentStore.all(c, book.organisationId(), code).getFirst();
    });
  }

  /** Names that files of this book wait for, once per session. The book must be locked. */
  static List<Condition> conditions(Connection c, Schedule s) throws SQLException {
    return unknown(c, s.book().organisationId(), s.book().bookId()).stream().filter(u -> !u.found())
        .map(u -> new Condition(Kind.INSTRUMENT_UNKNOWN,
            u.waiting().name().label() + ", session " + u.waiting().session(), u.waiting().session(), null))
        .distinct().toList();
  }

  private static List<Unknown> unknown(Connection c, UUID organisation, UUID bookId) throws SQLException {
    List<Waiting> waiting = InstrumentStore.waiting(c, bookId);
    if (waiting.isEmpty()) {
      return List.of();
    }
    Securities known =
        InstrumentStore.confirmed(c, organisation, InstrumentStore.latestConfirmation(c, organisation));
    return waiting.stream().map(w -> new Unknown(w, known.find(w.name(), w.day(), w.day()).size() == 1
        || w.role() == Role.ACTIVITY && known.find(w.name(), w.day(), w.session()).size() == 1)).toList();
  }

  private static Item item(List<Entry> versions) {
    Entry latest = versions.getFirst();
    return new Item(versions.stream().filter(e -> e.confirmation() != null).findFirst().orElse(null),
        latest.confirmation() == null ? latest : null);
  }

  /** One name for two instruments at the same time would leave it to chance which one a file means. */
  private static void requireFree(Connection c, UUID organisation, Security security) throws SQLException {
    Map<String, Security> others = new LinkedHashMap<>();
    for (Entry e : InstrumentStore.all(c, organisation, null)) {
      if (e.confirmation() != null && !e.version().security().id().equals(security.id())) {
        others.putIfAbsent(e.version().security().id(), e.version().security());
      }
    }
    for (Security other : others.values()) {
      Name shared = security.sharedWith(other);
      if (shared != null) {
        throw rejected("NAME_TAKEN", other.id() + " has the identifier " + shared.label() + " at the same time. End it there first");
      }
    }
  }

  /** Instruments are for every book of the organisation, so a role on one of them is not enough to change them. */
  private static GrantedBook change(Connection c, String actor, UUID bookId) throws SQLException {
    GrantedBook book = authorise(c, actor, bookId, Action.IMPORT);
    InstrumentStore.lock(c, book.organisationId());
    if (!BookStore.operatesAll(c, book.organisationId(), actor)) {
      throw new RefusedException(RefusedException.Kind.FORBIDDEN, "ALL_BOOKS_REQUIRED", "Instruments are for every book of "
          + "the organisation, so changing them needs the Operations role on all of them");
    }
    return book;
  }

  private static RefusedException stale() {
    return new RefusedException(RefusedException.Kind.STALE, "INSTRUMENT_CHANGED", "Somebody has proposed another version since you looked");
  }

  private static RefusedException missing() {
    return new RefusedException(RefusedException.Kind.NOT_FOUND, "NOT_FOUND", "There is no such version of an instrument");
  }
}
