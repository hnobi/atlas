package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;
import static atlas.domain.InvalidInputException.require;

import atlas.adapters.sources.RateSource.Answer;
import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchRow;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.Role;
import atlas.ingestion.SourceFile;
import atlas.integration.EcbAnswer.Rate;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** SQL for the reference rates an organisation collects. Nothing is ever changed, only added. */
public final class RateStore {
  public static final String PROVIDER = "ECB";

  public record Collection(long id, UUID organisationId, LocalDate firstDay) {}

  /** What was planned for a collection so far. Covered is the last day of the latest download that worked. */
  public record Progress(@Nullable Instant planned, @Nullable LocalDate covered) {}

  /** One version of a rate. The latest of a day and currency counts. */
  public record Observation(LocalDate day, String quote, BigDecimal rate, int version,
      @Nullable OffsetDateTime observedAt, OffsetDateTime recordedAt) {}

  /** The latest download, whatever became of it. */
  public record LastDownload(OffsetDateTime plannedAt, String state, int attempts, @Nullable String error) {}

  /** A rate in the files of a run that the provider has changed since. */
  public record Replaced(LocalDate day, String quote, BigDecimal used, BigDecimal now, OffsetDateTime changedAt) {}

  private record Change(String used, Replaced replaced) {}

  private RateStore() {}

  public static void collect(Connection c, UUID organisation, LocalDate firstDay) throws SQLException {
    execute(c, "insert into rate_collection (organisation_id, active, first_day) values (?, true, ?)",
        organisation, firstDay);
  }

  public static void stop(Connection c, UUID organisation) throws SQLException {
    execute(c, "insert into rate_collection (organisation_id, active) values (?, false)", organisation);
  }

  public static List<Collection> collections(Connection c) throws SQLException {
    return many(c, """
        select * from (select distinct on (organisation_id) * from rate_collection order by organisation_id, id desc) k
        where active order by id""",
        r -> new Collection(r.getLong("id"), uuid(r, "organisation_id"), r.getObject("first_day", LocalDate.class)));
  }

  public static Optional<Collection> collection(Connection c, UUID organisation) throws SQLException {
    return collections(c).stream().filter(k -> k.organisationId().equals(organisation)).findFirst();
  }

  /** One server at a time decides what an organisation downloads next. Held until the transaction ends. */
  public static void lock(Connection c, UUID organisation) throws SQLException {
    one(c, "select pg_advisory_xact_lock(hashtextextended('rates ' || ?, 0))", r -> true, organisation.toString());
  }

  public static Progress progress(Connection c, Collection k) throws SQLException {
    return one(c, """
        select max(planned_at) as planned, max(to_day) filter (where state = 'SUCCEEDED') as covered
        from job where kind = 'RATES' and rate_collection_id = ?""",
        r -> {
          OffsetDateTime planned = r.getObject("planned", OffsetDateTime.class);
          return new Progress(planned == null ? null : planned.toInstant(), r.getObject("covered", LocalDate.class));
        }, k.id()).orElseThrow();
  }

  /** Does nothing while another download of this organisation is unfinished. */
  public static void plan(Connection c, Collection k, LocalDate from, LocalDate to, Instant now) throws SQLException {
    execute(c, """
        insert into job (organisation_id, kind, rate_collection_id, from_day, to_day, planned_at)
        values (?, 'RATES', ?, ?, ?, ?)
        on conflict (organisation_id) where kind = 'RATES' and state in ('QUEUED', 'RUNNING') do nothing""",
        k.organisationId(), k.id(), from, to, at(now));
  }

  /** Keeps an answer before it is read, so that one nobody understands can be looked at. */
  public static long keep(Connection c, UUID organisation, long job, Answer answer, SourceFile content, Instant asked,
      Instant answered) throws SQLException {
    RunStore.storeFiles(c, organisation, content, Map.of());
    return one(c, """
        insert into fx_download (organisation_id, job_position, address, sha256, asked_at, answered_at)
        values (?, ?, ?, ?, ?, ?) returning id""",
        r -> r.getLong("id"), organisation, job, answer.address(), content.sha256(), at(asked), at(answered))
        .orElseThrow();
  }

  /**
   * Adds the rates that are new, and a version of those that differ. An answer that lacks a rate given earlier is
   * refused as a whole, because that is no correction anybody has described.
   */
  public static void add(Connection c, UUID organisation, long download, List<Rate> rates, LocalDate from,
      LocalDate to) throws SQLException {
    Map<String, Observation> known = new HashMap<>();
    for (Observation o : observations(c, organisation, from, to)) {
      known.put(o.day() + o.quote(), o); // The last version stays.
    }
    for (Rate r : rates) {
      Observation before = known.remove(r.day() + r.quote());
      if (before == null || before.rate().compareTo(r.rate()) != 0) {
        execute(c, """
            insert into fx_observation (organisation_id, download_id, row_number, provider, session, base_ccy,
              quote_ccy, rate, observed_at, version) values (?, ?, ?, ?, ?, 'EUR', ?, ?, ?, ?)""",
            organisation, download, r.row(), PROVIDER, r.day(), r.quote(), r.rate(),
            r.observedAt() == null ? null : at(r.observedAt()), before == null ? 1 : before.version() + 1);
      }
    }
    Observation lost = known.values().stream().findFirst().orElse(null);
    require(lost == null, "The answer no longer has a rate that was given earlier"
        + (lost == null ? "" : ", for " + lost.quote() + " on " + lost.day()));
  }

  /** Every version, by day, currency and version. */
  public static List<Observation> observations(Connection c, UUID organisation, LocalDate from, LocalDate to)
      throws SQLException {
    return many(c, """
        select * from fx_observation where organisation_id = ? and provider = ? and session between ? and ?
        order by session, quote_ccy, version""",
        r -> new Observation(r.getObject("session", LocalDate.class), r.getString("quote_ccy"),
            r.getBigDecimal("rate"), r.getInt("version"), r.getObject("observed_at", OffsetDateTime.class),
            r.getObject("recorded_at", OffsetDateTime.class)),
        organisation, PROVIDER, from, to);
  }

  public static Optional<LastDownload> lastDownload(Connection c, UUID organisation) throws SQLException {
    return one(c, """
        select planned_at, state, attempts, last_error from job
        where organisation_id = ? and kind = 'RATES' order by queue_position desc limit 1""",
        r -> new LastDownload(r.getObject("planned_at", OffsetDateTime.class), r.getString("state"),
            r.getInt("attempts"), r.getString("last_error")), organisation);
  }

  /**
   * The runs of a book whose files hold a rate that the provider has given and changed since. The files say what was
   * used, whoever wrote them. A rate that was never the provider's is not compared, because it may come from elsewhere.
   */
  public static Map<UUID, List<Replaced>> replaced(Connection c, UUID bookId) throws SQLException {
    List<Change> changes = many(c, """
        select old.session, old.quote_ccy, old.rate as used, latest.rate as now, latest.recorded_at
        from book b
        join fx_observation latest on latest.organisation_id = b.organisation_id and latest.version > 1
        join fx_observation old
          on (old.organisation_id, old.provider, old.session, old.base_ccy, old.quote_ccy)
            = (latest.organisation_id, latest.provider, latest.session, latest.base_ccy, latest.quote_ccy)
          and old.version < latest.version and latest.rate <> old.rate
        where b.id = ? and not exists (select 1 from fx_observation n
          where (n.organisation_id, n.provider, n.session, n.base_ccy, n.quote_ccy, n.version)
            = (latest.organisation_id, latest.provider, latest.session, latest.base_ccy, latest.quote_ccy,
              latest.version + 1))""",
        r -> {
          Replaced x = new Replaced(r.getObject("session", LocalDate.class), r.getString("quote_ccy"),
              r.getBigDecimal("used"), r.getBigDecimal("now"), r.getObject("recorded_at", OffsetDateTime.class));
          return new Change(key(x.day().toString(), x.quote(), x.used()), x);
        }, bookId);
    Map<UUID, List<Replaced>> found = new HashMap<>();
    if (changes.isEmpty()) {
      return found; // Nearly always. Otherwise only the runs of the days concerned are read.
    }
    Map<String, Replaced> byUse = new HashMap<>();
    changes.forEach(x -> byUse.put(x.used(), x.replaced()));
    Object[] days = changes.stream().map(x -> x.replaced().day()).distinct().toArray();
    java.sql.Array sessions = c.createArrayOf("date", days);
    for (UUID run : many(c, "select id from run where book_id = ? and (opening_session = any(?) or closing_session = any(?))",
        r -> uuid(r, "id"), bookId, sessions, sessions)) {
      List<Replaced> used = used(c, run, byUse);
      if (!used.isEmpty()) {
        found.put(run, used);
      }
    }
    return found;
  }

  /** The current runs among them with their closing sessions. */
  public static Map<UUID, LocalDate> replacedInCurrentRuns(Connection c, UUID bookId) throws SQLException {
    Map<UUID, List<Replaced>> all = replaced(c, bookId);
    Map<UUID, LocalDate> current = new HashMap<>();
    if (!all.isEmpty()) {
      many(c, """
          select id, closing_session from run r
          where book_id = ? and not exists (select 1 from run later where later.supersedes_id = r.id)""",
          r -> all.containsKey(uuid(r, "id"))
              ? current.put(uuid(r, "id"), r.getObject("closing_session", LocalDate.class)) : null, bookId);
    }
    return current;
  }

  private static List<Replaced> used(Connection c, UUID run, Map<String, Replaced> changes) throws SQLException {
    List<Replaced> used = new ArrayList<>();
    UUID organisation = one(c, "select organisation_id from run where id = ?", r -> uuid(r, "organisation_id"), run)
        .orElseThrow();
    for (BatchManifest batch : SourceStore.manifest(c, run).batches()) {
      if (batch.role() != Role.FX) {
        continue;
      }
      SourceFile file = MappingStore.content(c, organisation, batch.sha256()).orElseThrow();
      for (int row = 1; ; row++) {
        Optional<BatchRow> read = BatchValidator.row(file, row);
        if (read.isEmpty()) {
          break;
        }
        Map<String, String> v = read.get().values();
        String rate = v.getOrDefault("rate", "");
        if ("EUR".equals(v.get("base_ccy")) && rate.matches("[0-9]{1,20}(\\.[0-9]{1,20})?")) {
          Replaced change = changes.get(key(v.get("session_date"), v.get("quote_ccy"), new BigDecimal(rate)));
          if (change != null) {
            used.add(change);
          }
        }
      }
    }
    return used;
  }

  private static String key(@Nullable String day, @Nullable String quote, BigDecimal rate) {
    return day + " " + quote + " " + rate.stripTrailingZeros().toPlainString();
  }

  private static OffsetDateTime at(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
