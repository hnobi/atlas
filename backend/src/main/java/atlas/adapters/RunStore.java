package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;

import atlas.domain.ClosingBook;
import atlas.domain.FxFix;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** SQL for books, runs and results. Callers own the transaction. */
public final class RunStore {
  public record BookKey(UUID organisationId, UUID bookId) {}

  public record Accepted(UUID runId, int revision, UUID supersedes) {}

  /** A run's inputs exactly as submitted. */
  public record Inputs(UUID organisationId, UUID previousRunId, SourceFile manifest, Map<String, SourceFile> files) {}

  public record Result(String dataState, String riskState, String report) {}

  public record HistoryEntry(UUID runId, LocalDate openingSession, LocalDate closingSession, int revision,
      OffsetDateTime recordedAt, UUID supersedes, UUID supersededBy, UUID previousRunId, boolean openingSuperseded,
      String jobState, String dataState, String riskState, String manifestSha256, OffsetDateTime knowledgeCutoff,
      String buildVersion, String submittedBy) {}

  /** Which runs to list. Null means any. The cursor is the last run already seen. */
  public record RunFilter(String job, String data, String risk, LocalDate beforeSession, UUID afterId, int limit) {}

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

  public static Optional<Accepted> findRun(Connection c, BookKey book, String inputDigest) throws SQLException {
    return one(c, "select id, revision, supersedes_id from run where book_id = ? and input_digest = ?",
        r -> new Accepted(uuid(r, "id"), r.getInt("revision"), uuid(r, "supersedes_id")),
        book.bookId(), inputDigest);
  }

  /** Stores the inputs, the run and its job. The book must be locked. */
  public static Accepted insertRun(Connection c, BookKey book, RunManifest manifest, SourceFile manifestFile,
      Map<String, SourceFile> files, UUID previousRunId, String canonicalInput, String inputDigest,
      String buildVersion, String submittedBy) throws SQLException {
    UUID organisation = book.organisationId();
    storeFiles(c, organisation, manifestFile, files);
    Accepted latest = one(c, """
        select id, revision, supersedes_id from run
        where book_id = ? and opening_session = ? and closing_session = ? order by revision desc limit 1""",
        r -> new Accepted(uuid(r, "id"), r.getInt("revision"), uuid(r, "supersedes_id")),
        book.bookId(), manifest.openingSession(), manifest.closingSession()).orElse(null);
    Accepted run = new Accepted(
        UUID.randomUUID(), latest == null ? 1 : latest.revision() + 1, latest == null ? null : latest.runId());
    execute(c, """
        insert into run (organisation_id, id, book_id, opening_session, closing_session, revision, supersedes_id,
          previous_run_id, input_digest, canonical_input, manifest_sha256, knowledge_cutoff, build_version,
          submitted_by) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        organisation, run.runId(), book.bookId(), manifest.openingSession(), manifest.closingSession(),
        run.revision(), run.supersedes(), previousRunId, inputDigest, canonicalInput, manifestFile.sha256(),
        manifest.knowledgeCutoff().atOffset(ZoneOffset.UTC), buildVersion, submittedBy);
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
        select r.organisation_id, r.previous_run_id, f.sha256, f.content from run r
        join source_file f on f.organisation_id = r.organisation_id and f.sha256 = r.manifest_sha256
        where r.id = ?""",
        r -> new Inputs(uuid(r, "organisation_id"), uuid(r, "previous_run_id"),
            new SourceFile(r.getBytes("content"), r.getString("sha256")), files), runId);
  }

  /** Pass null for the closing book if the run was invalid. */
  public static void insertResult(Connection c, UUID organisation, UUID runId, Result result, ClosingBook close)
      throws SQLException {
    execute(c, """
        insert into run_result (organisation_id, run_id, data_state, risk_state, report, closing_cash_usd,
          closing_usd_per_eur, closing_gbp_per_eur)
        values (?, ?, ?, ?, ?, ?::numeric, ?::numeric, ?::numeric)""",
        organisation, runId, result.dataState(), result.riskState(), result.report(),
        close == null ? null : close.cash(), close == null ? null : close.fx().usdPerEur(),
        close == null ? null : close.fx().gbpPerEur());
    if (close == null) {
      return;
    }
    int position = 0;
    for (Map.Entry<String, BigDecimal> held : close.units().entrySet()) {
      execute(c, """
          insert into holding_result (organisation_id, run_id, instrument_id, report_position, units,
            closing_price_usd) values (?, ?, ?, ?, ?, ?)""",
          organisation, runId, held.getKey(), position++, held.getValue(), close.prices().get(held.getKey()));
    }
  }

  public static Optional<Result> result(Connection c, UUID runId) throws SQLException {
    return one(c, "select data_state, risk_state, report from run_result where run_id = ?",
        r -> new Result(r.getString("data_state"), r.getString("risk_state"), r.getString("report")), runId);
  }

  /** The close a later session opens from, or empty if the run produced no figures. */
  public static Optional<ClosingBook> closingBook(Connection c, UUID runId) throws SQLException {
    Map<String, BigDecimal> units = new LinkedHashMap<>();
    Map<String, BigDecimal> prices = new HashMap<>();
    many(c, """
        select instrument_id, units, closing_price_usd from holding_result
        where run_id = ? order by report_position""", r -> {
          prices.put(r.getString("instrument_id"), r.getBigDecimal("closing_price_usd"));
          return units.put(r.getString("instrument_id"), r.getBigDecimal("units"));
        }, runId);
    return one(c, """
        select r.closing_session, s.data_state, s.closing_cash_usd, s.closing_usd_per_eur, s.closing_gbp_per_eur
        from run_result s join run r on r.id = s.run_id where s.run_id = ? and s.data_state <> 'INVALID'""",
        r -> new ClosingBook(r.getObject("closing_session", LocalDate.class),
            r.getString("data_state").equals("READY_FOR_REVIEW"), r.getBigDecimal("closing_cash_usd"), units, prices,
            new FxFix(r.getBigDecimal("closing_usd_per_eur"), r.getBigDecimal("closing_gbp_per_eur"))), runId);
  }

  // The opening is superseded if the run it came from was corrected, or did not exist yet and now does.
  private static final String RUNS = """
      select r.*, later.id as superseded_by, j.state as job_state, s.data_state, s.risk_state,
        exists (select 1 from run p where p.book_id = r.book_id and p.closing_session = r.opening_session
          and p.id is distinct from r.previous_run_id
          and not exists (select 1 from run q where q.supersedes_id = p.id)) as opening_superseded
      from run r
      join book b on b.id = r.book_id
      join organisation o on o.id = r.organisation_id
      join job j on j.run_id = r.id
      left join run later on later.supersedes_id = r.id
      left join run_result s on s.run_id = r.id
      """;

  private static final Sql.RowMapper<HistoryEntry> RUN = r -> new HistoryEntry(uuid(r, "id"),
      r.getObject("opening_session", LocalDate.class), r.getObject("closing_session", LocalDate.class),
      r.getInt("revision"), r.getObject("recorded_at", OffsetDateTime.class), uuid(r, "supersedes_id"),
      uuid(r, "superseded_by"), uuid(r, "previous_run_id"), r.getBoolean("opening_superseded"),
      r.getString("job_state"), r.getString("data_state"), r.getString("risk_state"),
      r.getString("manifest_sha256"), r.getObject("knowledge_cutoff", OffsetDateTime.class),
      r.getString("build_version"), r.getString("submitted_by"));

  public static List<HistoryEntry> history(Connection c, String organisation, String book) throws SQLException {
    return many(c, RUNS + "where o.name = ? and b.name = ? order by r.closing_session, r.revision",
        RUN, organisation, book);
  }

  /** Newest session first, then by ID, so pages stay stable while runs are added. */
  public static List<HistoryEntry> runs(Connection c, UUID bookId, RunFilter f) throws SQLException {
    return many(c, RUNS + """
        where r.book_id = ?
          and (?::text is null or j.state = ?) and (?::text is null or s.data_state = ?)
          and (?::text is null or s.risk_state = ?)
          and (?::date is null or r.closing_session < ? or r.closing_session = ? and r.id > ?::uuid)
        order by r.closing_session desc, r.id limit ?""", RUN,
        bookId, f.job(), f.job(), f.data(), f.data(), f.risk(), f.risk(),
        f.beforeSession(), f.beforeSession(), f.beforeSession(), f.afterId(), f.limit());
  }

  public static Optional<HistoryEntry> run(Connection c, UUID bookId, UUID runId) throws SQLException {
    return one(c, RUNS + "where r.book_id = ? and r.id = ?", RUN, bookId, runId);
  }

  /** Every version of one pair of sessions, oldest first. */
  public static List<HistoryEntry> revisions(Connection c, UUID bookId, LocalDate opening, LocalDate closing)
      throws SQLException {
    return many(c, RUNS + "where r.book_id = ? and r.opening_session = ? and r.closing_session = ? order by r.revision",
        RUN, bookId, opening, closing);
  }

  public static List<NamedDigest> inputDigests(Connection c, UUID runId) throws SQLException {
    return many(c, "select name, sha256 from run_input where run_id = ? order by name",
        r -> new NamedDigest(r.getString("name"), r.getString("sha256")), runId);
  }
}
