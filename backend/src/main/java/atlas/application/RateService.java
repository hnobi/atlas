package atlas.application;

import static atlas.application.BookService.authorise;
import static atlas.domain.InvalidInputException.require;

import atlas.adapters.Database;
import atlas.adapters.JobStore;
import atlas.adapters.JobStore.Download;
import atlas.adapters.RateStore;
import atlas.adapters.RateStore.Collection;
import atlas.adapters.RateStore.LastDownload;
import atlas.adapters.RateStore.Observation;
import atlas.adapters.RateStore.Progress;
import atlas.adapters.ScheduleStore.Condition;
import atlas.adapters.ScheduleStore.Kind;
import atlas.adapters.ScheduleStore.Schedule;
import atlas.adapters.sources.RateSource;
import atlas.adapters.sources.RateSource.Answer;
import atlas.application.BookRole.Action;
import atlas.domain.EcbDays;
import atlas.domain.InvalidInputException;
import atlas.domain.TradingCalendar;
import atlas.ingestion.SourceFile;
import atlas.integration.EcbAnswer;
import atlas.integration.EcbAnswer.Rate;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Collects the euro reference rates of the European Central Bank. They are shown and watched, and no calculation uses
 * them yet. A rate that did not arrive stays missing: nothing is carried over from another day.
 */
public final class RateService {
  /** What Atlas can calculate with. */
  public static final List<String> CURRENCIES = List.of("GBP", "USD");
  /** How far back each download looks for changed rates. */
  private static final int LOOK_BACK_DAYS = 30;
  private static final Duration ASK_AGAIN = Duration.ofMinutes(30);
  private static final Duration LEASE = Duration.ofMinutes(5);
  private static final Duration BEFORE_DEADLINE = Duration.ofHours(2);
  private static final int MOST_DAYS = 100;

  public enum DayState { PUBLISHED, CLOSED, MISSING, NOT_DUE, NOT_COLLECTED }

  /** The latest version of each rate, and before them every one that it replaced. */
  public record Day(LocalDate day, DayState state, Map<String, List<Observation>> rates) {}

  /** First day is null if nothing is collected now. What was collected before is still shown. */
  public record Rates(@Nullable LocalDate firstDay, LocalDate from, LocalDate to, List<Day> days,
      @Nullable LastDownload last) {}

  public record Processed(UUID organisation, LocalDate from, LocalDate to, @Nullable String error) {}

  private final Database database;
  private final RateSource source;
  private final Clock clock;

  public RateService(Database database, RateSource source, Clock clock) {
    this.database = database;
    this.source = source;
    this.clock = clock;
  }

  /** Given again, everything from the first day on is downloaded and compared again. */
  public void collect(String organisation, LocalDate firstDay) {
    require(!firstDay.isBefore(EcbDays.FIRST) && !firstDay.isAfter(LocalDate.ofInstant(clock.instant(), EcbDays.ZONE)),
        "The first day must be from " + EcbDays.FIRST + " to today");
    database.inTransaction(c -> {
      RateStore.collect(c, SourceService.organisation(c, organisation), firstDay);
      return null;
    });
  }

  /** Asks for nothing more. What is stored stays. */
  public void stop(String organisation) {
    database.inTransaction(c -> {
      RateStore.stop(c, SourceService.organisation(c, organisation));
      return null;
    });
  }

  /** Plans what is due and downloads it. Takes nothing further once told to stop. */
  public List<Processed> work(String worker, BooleanSupplier stopping) {
    for (Collection k : database.inTransaction(RateStore::collections)) {
      plan(k);
    }
    JobStore jobs = new JobStore(database, LEASE, Set.of());
    List<Processed> processed = new ArrayList<>();
    while (!stopping.getAsBoolean()) {
      Optional<Download> next = jobs.claimDownload(worker);
      if (next.isEmpty()) {
        break;
      }
      Download d = next.get();
      processed.add(new Processed(d.organisationId(), d.from(), d.to(), download(jobs, d)));
    }
    return processed;
  }

  /**
   * Once for every day that has rates, and every half hour while those of the latest are missing or the first download
   * has not worked. Looks back over some weeks, because that is the only way to notice that a rate was changed.
   */
  private void plan(Collection k) {
    Instant now = clock.instant();
    LocalDate day = EcbDays.latest(now);
    if (day.isBefore(k.firstDay())) {
      return;
    }
    database.inTransaction(c -> {
      RateStore.lock(c, k.organisationId());
      Progress p = RateStore.progress(c, k);
      boolean unfinished = p.covered() == null || !missing(versions(c, k.organisationId(), day, day), day).isEmpty();
      if (p.planned() == null || p.planned().isBefore(EcbDays.askFrom(day))
          || unfinished && !p.planned().isAfter(now.minus(ASK_AGAIN))) {
        LocalDate from = k.firstDay();
        if (p.covered() != null) { // Also after Atlas was off for longer than it looks back.
          LocalDate back = day.minusDays(LOOK_BACK_DAYS);
          from = later(from, back.isBefore(p.covered()) ? back : p.covered());
        }
        RateStore.plan(c, k, from, day, now);
      }
      return null;
    });
  }

  private static LocalDate later(LocalDate one, LocalDate other) {
    return one.isAfter(other) ? one : other;
  }

  /** Returns what went wrong, or null. */
  private @Nullable String download(JobStore jobs, Download d) {
    try {
      Instant asked = clock.instant();
      Answer answer = source.fetch(CURRENCIES, d.from(), d.to());
      Instant answered = clock.instant();
      SourceFile content = SourceFile.of(answer.content());
      long kept = database.inTransaction(
          c -> RateStore.keep(c, d.organisationId(), d.claim().job(), answer, content, asked, answered));
      List<Rate> rates = EcbAnswer.read(content, CURRENCIES, d.from(), d.to());
      return jobs.complete(d.claim(), c -> RateStore.add(c, d.organisationId(), kept, rates, d.from(), d.to()))
          ? null : "Lease lost, result discarded";
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt(); // Atlas is stopping. The job is done again when its lease ends.
      return "Interrupted";
    } catch (IOException e) {
      return failed(jobs, d, e.getMessage());
    } catch (InvalidInputException e) {
      jobs.refuse(d.claim(), e.getMessage()); // The same answer would be refused again. The next plan asks anew.
      return e.getMessage();
    } catch (RuntimeException e) {
      return failed(jobs, d, e.getClass().getSimpleName());
    }
  }

  private static String failed(JobStore jobs, Download d, String error) {
    jobs.fail(d.claim(), error);
    return error;
  }

  /** Every version of each rate by day and currency, the last one last. */
  private static Map<LocalDate, Map<String, List<Observation>>> versions(Connection c, UUID organisation, LocalDate from,
      LocalDate to) throws SQLException {
    Map<LocalDate, Map<String, List<Observation>>> days = new HashMap<>();
    for (Observation o : RateStore.observations(c, organisation, from, to)) {
      days.computeIfAbsent(o.day(), d -> new TreeMap<>()).computeIfAbsent(o.quote(), q -> new ArrayList<>()).add(o);
    }
    return days;
  }

  private static List<String> missing(Map<LocalDate, Map<String, List<Observation>>> days, LocalDate day) {
    Map<String, List<Observation>> rates = days.getOrDefault(day, Map.of());
    return CURRENCIES.stream().filter(q -> !rates.containsKey(q)).toList();
  }

  /**
   * What is wrong with the rates a scheduled book needs: sessions without one shortly before their files are due, and
   * current runs that used a rate which was changed since. Silent for an organisation that collects none.
   */
  static List<Condition> conditions(Connection c, Schedule s, TradingCalendar calendar, Instant now)
      throws SQLException {
    List<Condition> wrong = new ArrayList<>();
    Optional<Collection> k = RateStore.collection(c, s.book().organisationId());
    if (k.isPresent()) {
      LocalDate last = LocalDate.ofInstant(now, EcbDays.ZONE);
      Map<LocalDate, Map<String, List<Observation>>> stored =
          versions(c, s.book().organisationId(), later(k.get().firstDay(), s.firstSession()), last);
      for (LocalDate session : calendar.closes().keySet()) {
        if (session.isBefore(s.firstSession()) || session.isBefore(k.get().firstDay()) || session.isAfter(last)
            || EcbDays.closed(session)) {
          continue;
        }
        Instant needed = calendar.closeOf(session).plus(Duration.ofMinutes(s.deadlineMinutes())).minus(BEFORE_DEADLINE);
        if (!now.isBefore(needed) && !now.isBefore(EcbDays.lateFrom(session)) && !missing(stored, session).isEmpty()) {
          wrong.add(new Condition(Kind.RATE_MISSING, session.toString(), session, null));
        }
      }
      for (Map.Entry<UUID, LocalDate> run : RateStore.replacedInCurrentRuns(c, s.book().bookId()).entrySet()) {
        wrong.add(new Condition(Kind.RATE_REPLACED, run.getKey().toString(), run.getValue(), run.getKey()));
      }
    }
    return wrong;
  }

  /** Newest day first. Both days are included, and without them it is the last month. */
  public Rates rates(String actor, UUID bookId, @Nullable LocalDate from, @Nullable LocalDate to) {
    Instant now = clock.instant();
    LocalDate last = to == null ? LocalDate.ofInstant(now, EcbDays.ZONE) : to;
    LocalDate first = from == null ? last.minusDays(LOOK_BACK_DAYS) : from;
    require(!first.isAfter(last) && ChronoUnit.DAYS.between(first, last) < MOST_DAYS,
        "from must not be after to, and at most " + MOST_DAYS + " days can be shown");
    return database.inTransaction(c -> {
      UUID organisation = authorise(c, actor, bookId, Action.READ).organisationId();
      LocalDate start = RateStore.collection(c, organisation).map(Collection::firstDay).orElse(null);
      Map<LocalDate, Map<String, List<Observation>>> stored = versions(c, organisation, first, last);
      List<Day> days = new ArrayList<>();
      for (LocalDate day = last; !day.isBefore(first); day = day.minusDays(1)) {
        days.add(new Day(day, state(stored, day, start, now), stored.getOrDefault(day, Map.of())));
      }
      return new Rates(start, first, last, days, RateStore.lastDownload(c, organisation).orElse(null));
    });
  }

  private static DayState state(Map<LocalDate, Map<String, List<Observation>>> stored, LocalDate day,
      @Nullable LocalDate start, Instant now) {
    if (missing(stored, day).isEmpty()) {
      return DayState.PUBLISHED;
    }
    if (EcbDays.closed(day)) {
      return DayState.CLOSED;
    }
    if (now.isBefore(EcbDays.lateFrom(day))) {
      return DayState.NOT_DUE;
    }
    return start == null || day.isBefore(start) ? DayState.NOT_COLLECTED : DayState.MISSING;
  }
}
