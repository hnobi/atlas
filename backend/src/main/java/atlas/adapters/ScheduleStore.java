package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;

import atlas.adapters.RunStore.BookKey;
import atlas.ingestion.SourceFile;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** SQL for schedules and incidents, and the figures that show whether Atlas is healthy. */
public final class ScheduleStore {
  public enum Kind {
    MISSING_INPUT, REFUSED_INPUT, INBOX_UNAVAILABLE, CALENDAR_ENDING, CALCULATION_LATE, CALCULATION_FAILED,
    RUN_BLOCKED, RUN_INVALID, IMPORT_REFUSED, RULES_REPLACED,
    OPENING_SUPERSEDED, IMPORT_WAITING, RATE_MISSING, RATE_REPLACED, INSTRUMENT_UNKNOWN;

    /** True if neither the missing sessions, the waiting imports nor the list of runs shows it. */
    boolean alone() {
      return this == REFUSED_INPUT || this == INBOX_UNAVAILABLE || this == CALENDAR_ENDING
          || this == CALCULATION_LATE || this == IMPORT_REFUSED || this == INSTRUMENT_UNKNOWN || aboutRates();
    }

    public boolean aboutRates() {
      return this == RATE_MISSING || this == RATE_REPLACED;
    }
  }

  public record Schedule(BookKey book, String organisation, String name, byte[] calendar, LocalDate firstSession,
      int deadlineMinutes, String inbox) {}

  /** Something that is wrong now. The same kind and subject is the same incident. */
  public record Condition(Kind kind, String subject, LocalDate session, UUID runId) {}

  public record Incident(UUID id, UUID bookId, Kind kind, String subject, LocalDate session, UUID runId,
      OffsetDateTime openedAt, OffsetDateTime resolvedAt, boolean openAlerted) {}

  public record Health(int queuedJobs, long oldestQueuedSeconds, int runningJobs, int expiredLeases,
      int retriedJobs, int failedJobs, Double medianLatencySeconds, Double slowestLatencySeconds,
      int openIncidents, int unsentAlerts, int schedules, Long oldestCheckSeconds) {}

  private static final Sql.RowMapper<Incident> INCIDENT = r -> new Incident(uuid(r, "id"), uuid(r, "book_id"),
      Kind.valueOf(r.getString("kind")), r.getString("subject"), r.getObject("session", LocalDate.class),
      uuid(r, "run_id"), r.getObject("opened_at", OffsetDateTime.class),
      r.getObject("resolved_at", OffsetDateTime.class), r.getObject("open_alert_at") != null);

  private static final String CURRENT = "(select distinct on (book_id) * from schedule order by book_id, id desc)";

  private ScheduleStore() {}

  public static void set(Connection c, BookKey book, SourceFile calendar, LocalDate firstSession,
      int deadlineMinutes, String inbox) throws SQLException {
    RunStore.storeFiles(c, book.organisationId(), calendar, Map.of());
    execute(c, """
        insert into schedule (organisation_id, book_id, active, calendar_sha256, first_session, deadline_minutes,
          inbox) values (?, ?, true, ?, ?, ?, ?)""",
        book.organisationId(), book.bookId(), calendar.sha256(), firstSession, deadlineMinutes, inbox);
  }

  /** Nothing watches the book any more, so nothing may stay open as if it were being watched. */
  public static void stop(Connection c, BookKey book, Instant now) throws SQLException {
    execute(c, "insert into schedule (organisation_id, book_id, active) values (?, ?, false)",
        book.organisationId(), book.bookId());
    reconcile(c, book, List.of(), now);
  }

  public static List<Schedule> active(Connection c) throws SQLException {
    return many(c, "select s.*, o.name as organisation, b.name, f.content from " + CURRENT + """
         s join book b on b.id = s.book_id join organisation o on o.id = s.organisation_id
        join source_file f on f.organisation_id = s.organisation_id and f.sha256 = s.calendar_sha256
        where s.active order by o.name, b.name""",
        r -> new Schedule(new BookKey(uuid(r, "organisation_id"), uuid(r, "book_id")), r.getString("organisation"),
            r.getString("name"), r.getBytes("content"), r.getObject("first_session", LocalDate.class),
            r.getInt("deadline_minutes"), r.getString("inbox")));
  }

  /**
   * Sessions with an import by a person that nobody has calculated, although nothing newer took its place. What
   * the schedule imported waits for a reason that is reported itself.
   */
  public static Set<LocalDate> forgotten(Connection c, UUID bookId, String schedule, Instant before)
      throws SQLException {
    Set<UUID> newer = BookStore.newer(c, bookId);
    return BookStore.waiting(c, bookId).stream()
        .filter(i -> !i.importedBy().equals(schedule) && !i.sessionRemoved() && newer.contains(i.manifestId())
            && !i.receivedAt().toInstant().isAfter(before))
        .map(BookStore.ImportEntry::closingSession).collect(Collectors.toSet());
  }

  /** Closing sessions with anything imported or calculated, whatever became of it. */
  public static List<LocalDate> arrived(Connection c, UUID bookId) throws SQLException {
    List<LocalDate> sessions = new ArrayList<>(many(c, "select distinct closing_session from run where book_id = ?",
        r -> r.getObject("closing_session", LocalDate.class), bookId));
    BookStore.waiting(c, bookId).forEach(i -> sessions.add(i.closingSession()));
    return sessions;
  }

  /**
   * What is wrong with the current runs of a book. After a correction the later sessions can only be calculated
   * one by one, so only the first of them is reported.
   */
  public static List<Condition> runConditions(Connection c, UUID bookId, Instant lateBefore) throws SQLException {
    return many(c, "select * from (select id, closing_session, case when job_state = 'FAILED' "
        + "then 'CALCULATION_FAILED' when job_state <> 'SUCCEEDED' and recorded_at < ? then 'CALCULATION_LATE' "
        + "when data_state = 'BLOCKED' then 'RUN_BLOCKED' when data_state = 'INVALID' then 'RUN_INVALID' "
        + "when rules_replaced then 'RULES_REPLACED' when opening_superseded and closing_session = min(closing_session) "
        + "filter (where opening_superseded or rules_replaced) over () then 'OPENING_SUPERSEDED' end as kind "
        + "from (" + RunStore.RUNS + "where later.id is null) t where not session_removed) k where kind is not null",
        r -> new Condition(Kind.valueOf(r.getString("kind")), r.getString("id"),
            r.getObject("closing_session", LocalDate.class), uuid(r, "id")), at(lateBefore), bookId,
        RunStore.changed(c, bookId));
  }

  /** Opens what is newly wrong and resolves what no longer is. The book must be locked. */
  public static void reconcile(Connection c, BookKey book, List<Condition> wrong, Instant now) throws SQLException {
    List<Condition> known = new ArrayList<>();
    for (Incident i : open(c, book.bookId())) {
      Condition condition = new Condition(i.kind(), i.subject(), i.session(), i.runId());
      known.add(condition);
      if (!wrong.contains(condition)) {
        execute(c, "update incident set resolved_at = ? where id = ?", at(now), i.id());
      }
    }
    for (Condition w : wrong) {
      if (!known.contains(w)) {
        execute(c, """
            insert into incident (organisation_id, book_id, kind, subject, session, run_id, opened_at)
            values (?, ?, ?, ?, ?, ?, ?)""",
            book.organisationId(), book.bookId(), w.kind().name(), w.subject(), w.session(), w.runId(), at(now));
      }
    }
  }

  public static void checked(Connection c, BookKey book, Instant now) throws SQLException {
    execute(c, """
        insert into schedule_check (organisation_id, book_id, checked_at) values (?, ?, ?)
        on conflict (book_id) do update set checked_at = excluded.checked_at""",
        book.organisationId(), book.bookId(), at(now));
  }

  public static List<Incident> open(Connection c, UUID bookId) throws SQLException {
    return many(c, "select * from incident where book_id = ? and resolved_at is null "
        + "order by session nulls first, kind, subject", INCIDENT, bookId);
  }

  /** Incidents whose opening or resolution has not been announced, oldest first. */
  public static List<Incident> unannounced(Connection c) throws SQLException {
    return many(c, "select * from incident where open_alert_at is null "
        + "or resolved_at is not null and resolved_alert_at is null order by opened_at, id limit 100", INCIDENT);
  }

  public static void announced(Connection c, UUID incident, boolean resolution) throws SQLException {
    execute(c, "update incident set " + (resolution ? "resolved_alert_at" : "open_alert_at")
        + " = now() where id = ?", incident);
  }

  public static List<UUID> finishedRuns(Connection c) throws SQLException {
    return many(c, "select run_id from run_result order by computed_at, run_id", r -> uuid(r, "run_id"));
  }

  public record Stored(long files, long damaged, OffsetDateTime latestRun, OffsetDateTime latestImport) {}

  /** Recomputes the digest of every stored file and published report. */
  public static Stored stored(Connection c) throws SQLException {
    return one(c, """
        select count(*) as files, count(*) filter (where sha256 <> encode(sha256(content), 'hex')) as damaged,
          (select max(recorded_at) from run) as latest_run, (select max(received_at) from manifest) as latest_import
        from (select sha256, content from source_file union all select sha256, content from artifact) f""",
        r -> new Stored(r.getLong("files"), r.getLong("damaged"), r.getObject("latest_run", OffsetDateTime.class),
            r.getObject("latest_import", OffsetDateTime.class))).orElseThrow();
  }

  /** Latency covers the runs finished in the last day. Of the downloads only the latest counts, and only if it failed. */
  public static Health health(Connection c, Instant now) throws SQLException {
    return one(c, """
        select count(*) filter (where j.state = 'QUEUED') as queued,
          coalesce(max(extract(epoch from ?::timestamptz - r.recorded_at)) filter (where j.state = 'QUEUED'), 0) as oldest,
          count(*) filter (where j.state = 'RUNNING') as running,
          count(*) filter (where j.state = 'RUNNING' and j.lease_until < ?) as expired,
          count(*) filter (where j.attempts > 1) as retried,
          count(*) filter (where j.state = 'FAILED'
            and not exists (select 1 from run later where later.supersedes_id = r.id))
            + (select count(*) from (select distinct on (organisation_id) state, rate_collection_id from job
              where kind = 'RATES' order by organisation_id, queue_position desc) d where d.state = 'FAILED'
              and exists (select 1 from rate_collection k where k.id = d.rate_collection_id and not exists (
                select 1 from rate_collection n where n.organisation_id = k.organisation_id and n.id > k.id)))
            as failed,
          percentile_cont(0.5) within group (order by extract(epoch from s.computed_at - r.recorded_at))
            filter (where s.computed_at > ?::timestamptz - interval '1 day') as median,
          max(extract(epoch from s.computed_at - r.recorded_at))
            filter (where s.computed_at > ?::timestamptz - interval '1 day') as slowest,
          (select count(*) from incident where resolved_at is null) as incidents,
          (select count(*) from incident where open_alert_at is null
            or resolved_at is not null and resolved_alert_at is null) as unsent,
          (select count(*) from\s""" + CURRENT + """
             s where active) as schedules,
          (select max(extract(epoch from ?::timestamptz - coalesce(k.checked_at, s.recorded_at))) from\s""" + CURRENT + """
             s left join schedule_check k on k.book_id = s.book_id where s.active) as oldest_check
        from job j join run r on r.id = j.run_id left join run_result s on s.run_id = r.id""",
        r -> new Health(r.getInt("queued"), r.getLong("oldest"), r.getInt("running"), r.getInt("expired"),
            r.getInt("retried"), r.getInt("failed"), number(r.getBigDecimal("median")),
            number(r.getBigDecimal("slowest")), r.getInt("incidents"), r.getInt("unsent"), r.getInt("schedules"),
            r.getBigDecimal("oldest_check") == null ? null : r.getBigDecimal("oldest_check").longValue()),
        at(now), at(now), at(now), at(now), at(now)).orElseThrow();
  }

  private static Double number(BigDecimal seconds) {
    return seconds == null ? null : seconds.doubleValue();
  }

  private static OffsetDateTime at(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
