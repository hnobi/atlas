package atlas.application;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.Alerts;
import atlas.adapters.BookStore;
import atlas.adapters.BookStore.ImportEntry;
import atlas.adapters.BookStore.StoredManifest;
import atlas.adapters.Database;
import atlas.adapters.ReferenceStore;
import atlas.adapters.RunStore;
import atlas.application.RunService.Judged;
import atlas.application.RunService.Unconfirmed;
import atlas.adapters.RunStore.BookKey;
import atlas.adapters.ScheduleStore;
import atlas.adapters.ScheduleStore.Condition;
import atlas.adapters.ScheduleStore.Health;
import atlas.adapters.ScheduleStore.Incident;
import atlas.adapters.ScheduleStore.Kind;
import atlas.adapters.ScheduleStore.Schedule;
import atlas.adapters.ScheduleStore.Stored;
import atlas.domain.InvalidInputException;
import atlas.domain.TradingCalendar;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.CalendarReader;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Limits;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Takes in what arrives, and notices what does not. Each check works everything out again from the inbox, the
 * calendar and the database, so a missed or repeated check does no harm.
 */
public final class ScheduleService {
  /** Not a person, so nobody's second-person check is affected. */
  static final String ACTOR = "scheduled import";
  private static final Duration SETTLED = Duration.ofMinutes(1);
  private static final Duration CALCULATION_LIMIT = Duration.ofMinutes(15);
  private static final Duration CALENDAR_NOTICE = Duration.ofDays(14);

  /** A folder of the inbox with a set that is not stored yet. Its files are not read yet either. */
  private record Waiting(Path folder, LocalDate session, Instant cutoff) {}

  /** A set that can be stored, with all its files in memory. */
  private record Arrival(SourceFile manifest, HashMap<String, SourceFile> files) {}

  private record Inbox(List<Waiting> waiting, List<Condition> wrong) {}

  public record Verified(Stored stored, int runs, Unconfirmed unconfirmed) {
    public boolean damaged() {
      return stored.damaged() > 0 || !unconfirmed.different().isEmpty();
    }

    /** Also false if some runs could not be recalculated at all. Nothing is known to be wrong with those. */
    public boolean sound() {
      return !damaged() && unconfirmed.unsupported().isEmpty();
    }
  }

  private final Database database;
  private final RunService runs;
  private final Clock clock;

  public ScheduleService(Database database, Clock clock) {
    this.database = database;
    this.runs = new RunService(database);
    this.clock = clock;
  }

  public void set(String organisation, String name, SourceFile calendarFile, LocalDate firstSession,
      Duration deadline, Path inbox) {
    Limits.requireSettings(calendarFile);
    TradingCalendar calendar = CalendarReader.read(calendarFile.content());
    require(calendar.closes().containsKey(firstSession), "The first session is not in the calendar");
    require(deadline.toMinutes() >= 1 && deadline.compareTo(Duration.ofDays(7)) <= 0,
        "The deadline must be from one minute to seven days after the close");
    require(Files.isDirectory(inbox), "The inbox is not a folder");
    database.inTransaction(c -> {
      BookKey book = RunService.registered(c, organisation, name);
      References.registerCalendar(c, book, calendarFile);
      References.requireLatestCalendar(c, book, calendarFile);
      ScheduleStore.set(c, book, calendarFile, firstSession, (int) deadline.toMinutes(),
          inbox.toAbsolutePath().normalize().toString());
      return null;
    });
  }

  public void stop(String organisation, String name) {
    database.inTransaction(c -> {
      ScheduleStore.stop(c, RunService.registered(c, organisation, name), clock.instant());
      return null;
    });
  }

  /** Checks every scheduled book once. A fault in one book does not stop the others. */
  public void check() {
    RuntimeException first = null;
    for (Schedule s : database.inTransaction(ScheduleStore::active)) {
      try {
        check(s);
      } catch (RuntimeException | Error e) { // Running out of memory in one book, for example.
        RuntimeException fault = e instanceof RuntimeException r ? r : new IllegalStateException(e);
        first = first == null ? fault : first;
      }
    }
    if (first != null) {
      throw first;
    }
  }

  /** Sends what has not been announced yet. Stops at the first failure, and the next check tries again. */
  public void announce(Alerts alerts) {
    for (Incident i : database.inTransaction(ScheduleStore::unannounced)) {
      if (!i.openAlerted() && !announce(alerts, i, false) || i.resolvedAt() != null && !announce(alerts, i, true)) {
        return;
      }
    }
  }

  private boolean announce(Alerts alerts, Incident i, boolean resolution) {
    if (!alerts.send(i, resolution)) {
      return false;
    }
    return database.inTransaction(c -> {
      ScheduleStore.announced(c, i.id(), resolution);
      return true;
    });
  }

  private void check(Schedule s) {
    Instant now = clock.instant();
    Inbox inbox = read(s, now);
    for (Waiting w : inbox.waiting()) { // One at a time, because many sets do not fit in memory together.
      Arrival a;
      try {
        a = arrival(s, w.folder());
      } catch (InvalidInputException | RefusedException e) {
        inbox.wrong().add(new Condition(Kind.REFUSED_INPUT, label(w.folder()), null, null));
        continue;
      }
      database.inTransaction(c -> {
        BookStore.lock(c, s.book().bookId());
        return BookStore.storeManifest(c, s.book(), a.manifest(), a.files(), ACTOR, null);
      });
    }
    List<Condition> refused = calculate(s);
    database.inTransaction(c -> {
      BookStore.lock(c, s.book().bookId());
      // A corrected calendar counts from its registration. The schedule keeps the one it was set with.
      TradingCalendar calendar = ReferenceStore.latestCalendar(c, s.book().bookId())
          .orElseGet(() -> CalendarReader.read(s.calendar()));
      List<Condition> wrong = new ArrayList<>(inbox.wrong());
      wrong.addAll(refused);
      List<LocalDate> arrived = ScheduleStore.arrived(c, s.book().bookId());
      Set<LocalDate> forgotten =
          ScheduleStore.forgotten(c, s.book().bookId(), ACTOR, now.minus(CALCULATION_LIMIT));
      for (LocalDate session : calendar.closes().keySet()) {
        Instant due = calendar.closeOf(session).plus(Duration.ofMinutes(s.deadlineMinutes()));
        if (session.isBefore(s.firstSession()) || now.isBefore(due)) {
          continue;
        }
        if (!arrived.contains(session)) {
          wrong.add(new Condition(Kind.MISSING_INPUT, session.toString(), session, null));
        } else if (forgotten.contains(session)) {
          wrong.add(new Condition(Kind.IMPORT_WAITING, session.toString(), session, null));
        }
      }
      LocalDate last = References.last(calendar);
      if (now.plus(CALENDAR_NOTICE).isAfter(last.atStartOfDay(ZoneOffset.UTC).toInstant())) {
        // After its last session nothing would be expected, so nothing would ever be missing.
        wrong.add(new Condition(Kind.CALENDAR_ENDING, calendar.id() + " " + calendar.version(), last, null));
      }
      wrong.addAll(ScheduleStore.runConditions(c, s.book().bookId(), now.minus(CALCULATION_LIMIT)));
      wrong.addAll(RateService.conditions(c, s, calendar, now));
      wrong.addAll(InstrumentService.conditions(c, s));
      ScheduleStore.reconcile(c, s.book(), wrong, now);
      ScheduleStore.checked(c, s.book(), now);
      return null;
    });
  }

  /** Each folder of the inbox holds one set. Nothing in it is changed. */
  private Inbox read(Schedule s, Instant now) {
    List<Waiting> waiting = new ArrayList<>();
    List<Condition> wrong = new ArrayList<>();
    try (DirectoryStream<Path> folders = Files.newDirectoryStream(Path.of(s.inbox()))) {
      for (Path folder : folders) {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) || !settled(folder, now)) {
          continue; // Still being copied, perhaps. If it never settles, the deadline passes.
        }
        try {
          SourceFile manifest = InputFiles.in(folder).open("manifest.json");
          if (!database.inTransaction(c -> BookStore.hasManifest(c, s.book().bookId(), manifest.sha256()))) {
            BatchValidator.requireFromOutside(manifest);
            RunManifest set = BatchValidator.readArriving(manifest);
            waiting.add(new Waiting(folder, set.closingSession(), set.knowledgeCutoff()));
          }
        } catch (InvalidInputException | RefusedException e) {
          wrong.add(new Condition(Kind.REFUSED_INPUT, label(folder), null, null));
        }
      }
    } catch (IOException | DirectoryIteratorException | UncheckedIOException e) {
      wrong.add(new Condition(Kind.INBOX_UNAVAILABLE, "inbox", null, null));
    }
    // A later cutoff corrects an earlier one, so it has to be calculated after it.
    waiting.sort(Comparator.comparing(Waiting::session).thenComparing(Waiting::cutoff)
        .thenComparing(w -> label(w.folder())));
    return new Inbox(waiting, wrong);
  }

  private static boolean settled(Path folder, Instant now) throws IOException {
    Instant limit = now.minus(SETTLED);
    try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
      for (Path f : files) {
        if (Files.getLastModifiedTime(f, LinkOption.NOFOLLOW_LINKS).toInstant().isAfter(limit)) {
          return false;
        }
      }
    }
    return !Files.getLastModifiedTime(folder).toInstant().isAfter(limit);
  }

  private Arrival arrival(Schedule s, Path folder) {
    SourceFile manifest = InputFiles.in(folder).open("manifest.json");
    HashMap<String, SourceFile> files = new HashMap<>();
    ValidationResult set = runs.judge(
        s.book().bookId(), manifest, InputFiles.recording(InputFiles.in(folder), files), true).set();
    require(set.accepted(), "The set has errors");
    require(set.manifest().organisation().equals(s.organisation()) && set.manifest().book().equals(s.name()),
        "The set is for another book");
    database.inTransaction(c -> {
      References.check(c, s.book(), set.manifest());
      return null;
    });
    return new Arrival(manifest, files);
  }

  /** The name comes from whoever delivers files, so only a plain one is repeated. */
  private static String label(Path folder) {
    String name = folder.getFileName().toString();
    return name.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,99}") ? name
        : "folder with an unusual name, " + SourceFile.of(name.getBytes(java.nio.charset.StandardCharsets.UTF_8))
            .sha256().substring(0, 8);
  }

  /**
   * Queues what the schedule imported. A set waits while the session it opens from is missing. One that knows less
   * than the current run is left for a person, who may still calculate it. Returns those that were refused, for
   * example because the policy was replaced after they arrived, unless something newer has taken their place.
   */
  private List<Condition> calculate(Schedule s) {
    List<Condition> refused = new ArrayList<>();
    for (ImportEntry i : database.inTransaction(c -> BookStore.waiting(c, s.book().bookId()))) {
      if (!i.importedBy().equals(ACTOR) || i.sessionRemoved()) {
        continue; // An analyst decides when to calculate what someone imported by hand.
      }
      StoredManifest stored = database.inTransaction(
          c -> BookStore.manifest(c, s.book().bookId(), i.manifestId())).orElseThrow();
      try {
        // The rules may be stricter than when it was imported.
        Judged judged = runs.judge(s.book().bookId(), stored.manifest(), InputFiles.of(stored.files()), false);
        require(judged.set().accepted(), "The set has errors");
        RunManifest set = judged.set().manifest();
        database.inTransaction(c -> {
          BookStore.lock(c, s.book().bookId());
          // What it opens from was never expected. The first session itself may have been removed since.
          boolean first = set.openingSession().isBefore(s.firstSession());
          boolean older = RunStore.currentCutoff(c, s.book(), set.closingSession())
              .filter(current -> i.knowledgeCutoff().isBefore(current)).isPresent();
          if (!older && (first || RunStore.latestClosing(c, s.book(), set.openingSession()).isPresent())) {
            runs.accept(c, s.book(), judged, stored, ACTOR, () -> { });
          } else if (!older) {
            References.check(c, s.book(), set); // What it waits for may never come.
          }
          return null;
        });
      } catch (InvalidInputException | RefusedException e) {
        // It stays among the waiting imports, where calculating it by hand gives the reason.
        if (database.inTransaction(c -> BookStore.newer(c, s.book().bookId())).contains(i.manifestId())) {
          refused.add(new Condition(Kind.IMPORT_REFUSED, i.manifestId().toString(), i.closingSession(), null));
        }
      }
    }
    return refused;
  }

  public Health health() {
    return database.inTransaction(c -> ScheduleStore.health(c, clock.instant()));
  }

  /** Proves that a database, such as a restored one, is whole: every digest, and every run calculated again. */
  public Verified verify() {
    Stored stored = database.inTransaction(ScheduleStore::stored);
    List<UUID> finished = database.inTransaction(ScheduleStore::finishedRuns);
    return new Verified(stored, finished.size(), runs.unconfirmed(finished));
  }
}
