package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.executeAll;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;

import atlas.domain.Attribution;
import atlas.domain.BaseFigures;
import atlas.domain.CloseResult;
import atlas.domain.ClosingBook;
import atlas.domain.Currency;
import atlas.domain.CurrencyValuation;
import atlas.domain.FxFix;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** SQL for books, runs and results. Callers own the transaction. */
public final class RunStore {
  public record BookKey(UUID organisationId, UUID bookId) {}

  public record Accepted(UUID runId, int revision, UUID supersedes) {}

  /** A run's inputs exactly as submitted. */
  public record Inputs(UUID organisationId, UUID previousRunId, int method, SourceFile manifest,
      Map<String, SourceFile> files) {}

  public record Result(String dataState, String riskState, String report) {}

  /** Ingested is when Atlas first stored exactly these files, and null if that is not on record. */
  public record HistoryEntry(UUID runId, LocalDate openingSession, LocalDate closingSession, int revision,
      OffsetDateTime recordedAt, UUID supersedes, UUID supersededBy, UUID previousRunId, boolean openingSuperseded,
      boolean openingRejected, boolean openingUnreviewed, boolean rulesReplaced, boolean sessionRemoved, String jobState, String dataState, String riskState, String manifestSha256, OffsetDateTime knowledgeCutoff,
      int method, String buildVersion, String submittedBy, UUID manifestId, String reviewState, int attention,
      OffsetDateTime ingestedAt, OffsetDateTime calculatedAt) {}

  /** The last run already seen. */
  public record Cursor(int attention, LocalDate session, UUID runId) {}

  /**
   * Which runs to list. Null means any. Current leaves out superseded runs, and urgent puts those that need
   * someone first.
   */
  public record RunFilter(String job, String data, String risk, String review, LocalDate from, LocalDate to, String submittedBy,
      boolean current, boolean urgent, Cursor after, int limit) {}

  public record NamedDigest(String name, String sha256) {}

  private RunStore() {}

  public static void register(Connection c, String organisation, String book) throws SQLException {
    execute(c, "insert into organisation (name) values (?) on conflict do nothing", organisation);
    execute(c, """
        insert into book (organisation_id, name) select id, ? from organisation where name = ?
        on conflict do nothing""", book, organisation);
  }

  /** Locks the book until the transaction ends, so runs are accepted one at a time per book. */
  public static Optional<BookKey> lockBook(Connection c, String organisation, String book) throws SQLException {
    return one(c, """
        select b.organisation_id, b.id from book b join organisation o on o.id = b.organisation_id
        where o.name = ? and b.name = ? for update of b""",
        r -> new BookKey(uuid(r, "organisation_id"), uuid(r, "id")), organisation, book);
  }

  /** The run not yet superseded that closes on the given session. */
  public static Optional<UUID> latestClosing(Connection c, BookKey book, LocalDate session) throws SQLException {
    return one(c, """
        select id from run where book_id = ? and closing_session = ?
          and not exists (select 1 from run later where later.supersedes_id = run.id)""",
        r -> uuid(r, "id"), book.bookId(), session);
  }

  /** The FX policy that the current run closing on this session was made with, or empty if there was none. */
  public static Optional<String> closingFxPolicy(Connection c, BookKey book, LocalDate session) throws SQLException {
    return one(c, """
        select canonical_input::jsonb #>> '{fx_policy,closing,sha256}' as sha256 from run
        where book_id = ? and closing_session = ?
          and not exists (select 1 from run later where later.supersedes_id = run.id)""",
        r -> Optional.ofNullable(r.getString("sha256")), book.bookId(), session).flatMap(s -> s);
  }

  public static Optional<Accepted> findRun(Connection c, BookKey book, String inputDigest) throws SQLException {
    return one(c, "select id, revision, supersedes_id from run where book_id = ? and input_digest = ?",
        r -> new Accepted(uuid(r, "id"), r.getInt("revision"), uuid(r, "supersedes_id")),
        book.bookId(), inputDigest);
  }

  /**
   * True if calculating this session would leave one between it and the book's other runs uncalculated. A book
   * grows from its first run one session at a time, in either direction. Call it if no run closes on the opening.
   */
  public static boolean leavesGap(Connection c, BookKey book, LocalDate opening, LocalDate closing)
      throws SQLException {
    return one(c, """
        select 1 from run where book_id = ? having count(*) > 0 and (bool_or(closing_session < ?)
          or not bool_or(opening_session = ? or closing_session >= ? and opening_session <= ?))""",
        r -> true, book.bookId(), opening, closing, closing, closing).isPresent();
  }

  /** The knowledge cutoff of the run not yet superseded that closes on the given session. */
  public static Optional<OffsetDateTime> currentCutoff(Connection c, BookKey book, LocalDate session)
      throws SQLException {
    return one(c, """
        select knowledge_cutoff from run where book_id = ? and closing_session = ?
          and not exists (select 1 from run later where later.supersedes_id = run.id)""",
        r -> r.getObject("knowledge_cutoff", OffsetDateTime.class), book.bookId(), session);
  }

  /**
   * Stores the inputs, the run and its job. It supersedes the current run that closes on the same session, even if
   * that one opened on another because the calendar was wrong. The book must be locked.
   */
  public static Accepted insertRun(Connection c, BookKey book, RunManifest manifest, SourceFile manifestFile,
      Map<String, SourceFile> files, UUID previousRunId, String canonicalInput, String inputDigest,
      int method, String buildVersion, String submittedBy, UUID manifestId) throws SQLException {
    UUID organisation = book.organisationId();
    storeFiles(c, organisation, manifestFile, files);
    Accepted latest = one(c, """
        select id, revision, supersedes_id from run
        where book_id = ? and closing_session = ?
          and not exists (select 1 from run later where later.supersedes_id = run.id)""",
        r -> new Accepted(uuid(r, "id"), r.getInt("revision"), uuid(r, "supersedes_id")),
        book.bookId(), manifest.closingSession()).orElse(null);
    Accepted run = new Accepted(
        UUID.randomUUID(), latest == null ? 1 : latest.revision() + 1, latest == null ? null : latest.runId());
    execute(c, """
        insert into run (organisation_id, id, book_id, opening_session, closing_session, revision, supersedes_id,
          previous_run_id, input_digest, canonical_input, manifest_sha256, knowledge_cutoff, method,
          build_version, submitted_by, manifest_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        organisation, run.runId(), book.bookId(), manifest.openingSession(), manifest.closingSession(),
        run.revision(), run.supersedes(), previousRunId, inputDigest, canonicalInput, manifestFile.sha256(),
        manifest.knowledgeCutoff().atOffset(ZoneOffset.UTC), method, buildVersion, submittedBy,
        manifestId);
    for (Map.Entry<String, SourceFile> file : files.entrySet()) {
      execute(c, "insert into run_input (organisation_id, run_id, name, sha256) values (?, ?, ?, ?)",
          organisation, run.runId(), file.getKey(), file.getValue().sha256());
    }
    execute(c, "insert into job (organisation_id, run_id) values (?, ?)", organisation, run.runId());
    execute(c, "update book set revision = revision + 1 where id = ?", book.bookId());
    return run;
  }

  static void storeFiles(Connection c, UUID organisation, SourceFile manifest, Map<String, SourceFile> files)
      throws SQLException {
    storeFile(c, organisation, manifest);
    for (SourceFile file : files.values()) {
      storeFile(c, organisation, file);
    }
  }

  private static void storeFile(Connection c, UUID organisation, SourceFile file) throws SQLException {
    execute(c, "insert into source_file (organisation_id, sha256, content) values (?, ?, ?) on conflict do nothing",
        organisation, file.sha256(), file.content());
  }

  public static Optional<Inputs> inputs(Connection c, UUID runId) throws SQLException {
    Map<String, SourceFile> files = new HashMap<>();
    many(c, """
        select i.name, f.sha256, f.content from run_input i
        join source_file f on f.organisation_id = i.organisation_id and f.sha256 = i.sha256
        where i.run_id = ?""",
        r -> files.put(r.getString("name"), new SourceFile(r.getBytes("content"), r.getString("sha256"))), runId);
    return one(c, """
        select r.organisation_id, r.previous_run_id, r.method, f.sha256, f.content from run r
        join source_file f on f.organisation_id = r.organisation_id and f.sha256 = r.manifest_sha256
        where r.id = ?""",
        r -> new Inputs(uuid(r, "organisation_id"), uuid(r, "previous_run_id"), r.getInt("method"),
            new SourceFile(r.getBytes("content"), r.getString("sha256")), files), runId);
  }

  /** Pass null for the figures if the run was invalid. */
  public static void insertResult(Connection c, UUID organisation, UUID runId, Result result,
      @Nullable CloseResult figures) throws SQLException {
    ClosingBook close = figures == null ? null : figures.closingBook();
    CurrencyValuation currencies = figures == null ? null : figures.currencies();
    boolean columns = close != null && currencies == null;
    execute(c, """
        insert into run_result (organisation_id, run_id, data_state, risk_state, report, closing_cash_usd,
          closing_usd_per_eur, closing_gbp_per_eur, base_currency)
        values (?, ?, ?, ?, ?, ?::numeric, ?::numeric, ?::numeric, ?::text)""",
        organisation, runId, result.dataState(), result.riskState(), result.report(),
        columns ? close.cash().get(Currency.USD) : null, columns ? close.fx().usdPerEur() : null,
        columns ? close.fx().gbpPerEur() : null, currencies == null ? null : figures.figures().currency().code());
    if (close == null) {
      return;
    }
    List<Object[]> holdings = new ArrayList<>();
    close.units().forEach((id, units) -> holdings.add(
        new Object[] {organisation, runId, id, holdings.size(), units, columns ? close.prices().get(id) : null,
            columns ? null : close.prices().get(id), columns ? null : close.currencies().get(id).code()}));
    executeAll(c, """
        insert into holding_result (organisation_id, run_id, instrument_id, report_position, units,
          closing_price_usd, closing_price, currency) values (?, ?, ?, ?, ?, ?, ?, ?)""", holdings);
    insertMeasures(c, organisation, runId, figures.figures(), currencies != null);
    if (currencies != null) {
      executeAll(c, "insert into cash_result (organisation_id, run_id, currency, amount) values (?, ?, ?, ?)",
          close.cash().entrySet().stream().map(b -> new Object[] {organisation, runId, b.getKey().code(), b.getValue()})
              .toList());
      executeAll(c, "insert into fx_result (organisation_id, run_id, currency, quote_base, rate) values (?, ?, ?, ?, ?)",
          currencies.closingFx().perQuoteBase().entrySet().stream().map(r -> new Object[] {organisation, runId,
              r.getKey(), currencies.closingFx().quoteBase().code(), r.getValue()}).toList());
    }
  }

  private static void insertMeasures(Connection c, UUID organisation, UUID runId, BaseFigures f, boolean converts)
      throws SQLException {
    Attribution a = f.attribution();
    Map<String, BigDecimal> measures = new LinkedHashMap<>();
    measures.put("OPENING", f.opening());
    measures.put("CLOSING", f.closing());
    measures.put("NET_FLOW", f.flow());
    measures.put("PNL", a.economicPnl());
    measures.put("MARKET", a.market());
    measures.put("EXECUTION", a.execution());
    measures.put("INCOME", a.income());
    measures.put("FEES", a.fees());
    measures.put("INTEREST", a.interest());
    measures.put("TAXES", a.taxes());
    measures.put("CURRENCY", a.currency());
    if (converts) {
      measures.put("CONVERSION", a.conversion());
    }
    executeAll(c, "insert into run_measure (organisation_id, run_id, measure, amount, currency) values (?, ?, ?, ?, ?)",
        measures.entrySet().stream().map(m -> new Object[] {organisation, runId, m.getKey(), m.getValue(),
            f.currency().code()}).toList());
  }

  public static Optional<Result> result(Connection c, UUID runId) throws SQLException {
    return one(c, "select data_state, risk_state, report from run_result where run_id = ?",
        r -> new Result(r.getString("data_state"), r.getString("risk_state"), r.getString("report")), runId);
  }

  /** The close a later session opens from, or empty if the run produced no figures. */
  public static Optional<ClosingBook> closingBook(Connection c, UUID runId) throws SQLException {
    Map<String, BigDecimal> units = new LinkedHashMap<>();
    Map<String, BigDecimal> prices = new HashMap<>();
    Map<String, Currency> currencies = new HashMap<>();
    many(c, """
        select instrument_id, units, coalesce(closing_price, closing_price_usd) as price,
          coalesce(currency, 'USD') as currency from holding_result
        where run_id = ? order by report_position""", r -> {
          prices.put(r.getString("instrument_id"), r.getBigDecimal("price"));
          currencies.put(r.getString("instrument_id"), new Currency(r.getString("currency")));
          return units.put(r.getString("instrument_id"), r.getBigDecimal("units"));
        }, runId);
    Map<Currency, BigDecimal> cash = new HashMap<>();
    many(c, """
        select 'USD' as currency, closing_cash_usd as amount from run_result where run_id = ? and closing_cash_usd is not null
        union all select currency, amount from cash_result where run_id = ?""",
        r -> cash.put(new Currency(r.getString("currency")), r.getBigDecimal("amount")), runId, runId);
    return one(c, """
        select r.closing_session, s.data_state,
          coalesce(s.closing_usd_per_eur, (select rate from fx_result where run_id = s.run_id and currency = 'USD'))
            as closing_usd_per_eur,
          coalesce(s.closing_gbp_per_eur, (select rate from fx_result where run_id = s.run_id and currency = 'GBP'))
            as closing_gbp_per_eur
        from run_result s join run r on r.id = s.run_id where s.run_id = ? and s.data_state <> 'INVALID'""",
        r -> new ClosingBook(r.getObject("closing_session", LocalDate.class),
            r.getString("data_state").equals("READY_FOR_REVIEW"), cash, units, prices,
            currencies, new FxFix(r.getBigDecimal("closing_usd_per_eur"), r.getBigDecimal("closing_gbp_per_eur"))), runId);
  }

  /** The current runs whose policy or calendar no longer applies, as the JSON object that RUNS needs. */
  static String changed(Connection c, UUID bookId) throws SQLException {
    return ReferenceStore.changed(c, bookId).entrySet().stream()
        .map(e -> "\"" + e.getKey() + "\":\"" + e.getValue() + "\"").collect(Collectors.joining(",", "{", "}"));
  }

  /**
   * The runs of one book. The first two parameters are its ID and the result of changed(). An opening is
   * superseded if the run it came from was corrected or its rules replaced, or did not exist yet and now does, or
   * if sessions before it are missing. The same then holds for every session that follows from it. A session is
   * rejected from the rejection of one revision until that or a later one is approved, and holds what follows from
   * it too. A new revision alone changes nothing, because it may hold the same figures.
   */
  static final String RUNS = """
      with recursive target as (select ?::uuid as book_id, ?::jsonb as changed),
      reopened as (
        select r.id from run r join target on target.book_id = r.book_id
        where exists (select 1 from run p where p.book_id = r.book_id and p.closing_session = r.opening_session
            and p.id is distinct from r.previous_run_id
            and not exists (select 1 from run q where q.supersedes_id = p.id))
          or r.previous_run_id is null and exists (select 1 from run e
            where e.book_id = r.book_id and e.closing_session < r.opening_session)
          or target.changed ->> r.previous_run_id::text is not null
        union
        select n.id from reopened o join run n on n.previous_run_id = o.id),
      refused as (
        select r.id from run r join target on target.book_id = r.book_id
        where not exists (select 1 from run q where q.supersedes_id = r.id)
          and (select e.action from run q join review_event e on e.run_id = q.id
            where q.book_id = r.book_id and q.closing_session = r.closing_session
              and e.action in ('REJECT', 'APPROVE')
            order by q.revision desc, e.position desc limit 1) = 'REJECT'),
      doubted as (
        select n.id from refused f join run n on n.previous_run_id = f.id
        union
        select n.id from doubted o join run n on n.previous_run_id = o.id)
      select r.*, origin.received_at as ingested_at, s.computed_at as calculated_at, later.id as superseded_by, j.state as job_state, s.data_state, s.risk_state, m.id as manifest_id,
        case when pub.id is not null then 'PUBLISHED' when decision.action = 'SUBMIT' then 'SUBMITTED'
          when decision.action = 'REJECT' then 'REJECTED' when decision.action = 'APPROVE' then 'APPROVED'
          else 'DRAFT' end as review_state,
        r.id in (select id from reopened) as opening_superseded,
        r.id in (select id from refused) as rejected,
        r.id in (select id from doubted) as opening_rejected,
        r.previous_run_id is not null and coalesce((select e.action from review_event e
          where e.run_id = r.previous_run_id order by e.position desc limit 1), '') <> 'APPROVE' as opening_unreviewed,
        coalesce(target.changed ->> r.id::text = 'RULES_REPLACED', false) as rules_replaced,
        coalesce(target.changed ->> r.id::text = 'SESSION_REMOVED', false) as session_removed
      from target join run r on r.book_id = target.book_id
      join job j on j.run_id = r.id
      left join run later on later.supersedes_id = r.id
      left join run_result s on s.run_id = r.id
      left join source_file origin on origin.organisation_id = r.organisation_id and origin.sha256 = r.manifest_sha256
      left join manifest m on m.book_id = r.book_id
        and (r.manifest_id = m.id or r.manifest_id is null and not m.repeated and r.manifest_sha256 = m.sha256)
      left join publication pub on pub.run_id = r.id
      left join lateral (select e.action from review_event e where e.run_id = r.id
        order by e.position desc limit 1) decision on true
      """;

  /**
   * Lower is more urgent. Below WAITING, someone has to act before the session can be reviewed. A superseded
   * run, or one of a date that is no longer a session, needs nobody, whatever its state. After a rejection, someone
   * has to act on the rejected session, not on those that wait for it.
   */
  static final int WAITING = 4;
  static final String ATTENTION = """
      case when superseded_by is not null or session_removed then 7 when job_state = 'FAILED' then 0 when data_state = 'BLOCKED' then 1 when data_state = 'INVALID' then 2
        when opening_superseded or rules_replaced or review_state = 'REJECTED' then 3
        when job_state in ('QUEUED', 'RUNNING') or opening_rejected then 4 when risk_state = 'BREACH' then 5
        else 6 end""";

  private static final Sql.RowMapper<HistoryEntry> RUN = r -> new HistoryEntry(uuid(r, "id"),
      r.getObject("opening_session", LocalDate.class), r.getObject("closing_session", LocalDate.class),
      r.getInt("revision"), r.getObject("recorded_at", OffsetDateTime.class), uuid(r, "supersedes_id"),
      uuid(r, "superseded_by"), uuid(r, "previous_run_id"), r.getBoolean("opening_superseded"),
      r.getBoolean("opening_rejected"), r.getBoolean("opening_unreviewed"),
      r.getBoolean("rules_replaced"), r.getBoolean("session_removed"),
      r.getString("job_state"), r.getString("data_state"), r.getString("risk_state"),
      r.getString("manifest_sha256"), r.getObject("knowledge_cutoff", OffsetDateTime.class),
      r.getInt("method"), r.getString("build_version"), r.getString("submitted_by"), uuid(r, "manifest_id"), r.getString("review_state"),
      r.getInt("attention"), r.getObject("ingested_at", OffsetDateTime.class),
      r.getObject("calculated_at", OffsetDateTime.class));

  public static List<HistoryEntry> history(Connection c, String organisation, String book) throws SQLException {
    Optional<UUID> id = one(c, """
        select b.id from book b join organisation o on o.id = b.organisation_id where o.name = ? and b.name = ?""",
        r -> uuid(r, "id"), organisation, book);
    return id.isEmpty() ? List.of()
        : many(c, ranked("") + " order by closing_session, revision", RUN, id.get(),
            changed(c, id.get()));
  }

  private static String ranked(String where) {
    return "select t.*, " + ATTENTION + " as attention from (" + RUNS + where + ") t";
  }

  /** Newest session first, then by ID. Urgent runs come before that if the filter asks for them. */
  public static List<HistoryEntry> runs(Connection c, UUID bookId, RunFilter f) throws SQLException {
    Cursor after = f.after() == null ? new Cursor(-1, null, null) : f.after();
    return many(c, "select * from (" + ranked("") + """
        ) q cross join lateral (select case when ? then attention else 0 end as place) p
        where (?::text is null or job_state = ?) and (?::text is null or data_state = ?)
          and (?::text is null or risk_state = ?) and (?::text is null or review_state = ?) and (?::text is null or submitted_by = ?)
          and (?::date is null or closing_session >= ?) and (?::date is null or closing_session <= ?)
          and (not ? or superseded_by is null)
          and (?::date is null or place > ?
            or place = ? and (closing_session < ? or closing_session = ? and id > ?::uuid))
        order by place, closing_session desc, id limit ?""", RUN,
        bookId, changed(c, bookId), f.urgent(),
        f.job(), f.job(), f.data(), f.data(), f.risk(), f.risk(), f.review(), f.review(), f.submittedBy(),
        f.submittedBy(), f.from(), f.from(), f.to(), f.to(), f.current(), after.session(), after.attention(),
        after.attention(), after.session(), after.session(), after.runId(), f.limit());
  }

  public static Optional<HistoryEntry> run(Connection c, UUID bookId, UUID runId) throws SQLException {
    return one(c, ranked("where r.id = ?"), RUN, bookId, changed(c, bookId), runId);
  }

  /** Every version of one session, oldest first. A corrected calendar can change where it opens from. */
  public static List<HistoryEntry> revisions(Connection c, UUID bookId, LocalDate closing) throws SQLException {
    return many(c, ranked("where r.closing_session = ?") + " order by revision",
        RUN, bookId, changed(c, bookId), closing);
  }

  public static List<NamedDigest> inputDigests(Connection c, UUID runId) throws SQLException {
    return many(c, "select name, sha256 from run_input where run_id = ? order by name",
        r -> new NamedDigest(r.getString("name"), r.getString("sha256")), runId);
  }
}
