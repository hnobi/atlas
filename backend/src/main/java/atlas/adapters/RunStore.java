package atlas.adapters;

import atlas.domain.ClosingBook;
import atlas.domain.FxFix;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceFile;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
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

/** SQL for books, runs and results. Callers own the transaction. */
public final class RunStore {
  public record BookKey(UUID organisationId, UUID bookId) {}

  public record Accepted(UUID runId, int revision, UUID supersedes) {}

  /** A run's inputs exactly as submitted. */
  public record Inputs(UUID organisationId, UUID previousRunId, SourceFile manifest, Map<String, SourceFile> files) {}

  public record Result(String dataState, String riskState, String report) {}

  public record HistoryEntry(UUID runId, LocalDate openingSession, LocalDate closingSession, int revision,
      OffsetDateTime recordedAt, UUID supersedes, UUID supersededBy, UUID previousRunId, boolean openingSuperseded,
      String jobState, String dataState, String riskState, String manifestSha256, String buildVersion) {}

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
      String buildVersion) throws SQLException {
    UUID organisation = book.organisationId();
    storeFile(c, organisation, manifestFile);
    for (SourceFile file : files.values()) {
      storeFile(c, organisation, file);
    }
    Accepted latest = one(c, """
        select id, revision, supersedes_id from run
        where book_id = ? and opening_session = ? and closing_session = ? order by revision desc limit 1""",
        r -> new Accepted(uuid(r, "id"), r.getInt("revision"), uuid(r, "supersedes_id")),
        book.bookId(), manifest.openingSession(), manifest.closingSession()).orElse(null);
    Accepted run = new Accepted(
        UUID.randomUUID(), latest == null ? 1 : latest.revision() + 1, latest == null ? null : latest.runId());
    execute(c, """
        insert into run (organisation_id, id, book_id, opening_session, closing_session, revision, supersedes_id,
          previous_run_id, input_digest, canonical_input, manifest_sha256, knowledge_cutoff, build_version)
        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        organisation, run.runId(), book.bookId(), manifest.openingSession(), manifest.closingSession(),
        run.revision(), run.supersedes(), previousRunId, inputDigest, canonicalInput, manifestFile.sha256(),
        manifest.knowledgeCutoff().atOffset(ZoneOffset.UTC), buildVersion);
    for (Map.Entry<String, SourceFile> file : files.entrySet()) {
      execute(c, "insert into run_input (organisation_id, run_id, name, sha256) values (?, ?, ?, ?)",
          organisation, run.runId(), file.getKey(), file.getValue().sha256());
    }
    execute(c, "insert into job (organisation_id, run_id) values (?, ?)", organisation, run.runId());
    execute(c, "update book set revision = revision + 1 where id = ?", book.bookId());
    return run;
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

  public static List<HistoryEntry> history(Connection c, String organisation, String book) throws SQLException {
    // The opening is superseded if the run it came from was corrected, or did not exist yet and now does.
    return many(c, """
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
        where o.name = ? and b.name = ?
        order by r.closing_session, r.revision""",
        r -> new HistoryEntry(uuid(r, "id"), r.getObject("opening_session", LocalDate.class),
            r.getObject("closing_session", LocalDate.class), r.getInt("revision"),
            r.getObject("recorded_at", OffsetDateTime.class), uuid(r, "supersedes_id"), uuid(r, "superseded_by"),
            uuid(r, "previous_run_id"), r.getBoolean("opening_superseded"), r.getString("job_state"),
            r.getString("data_state"), r.getString("risk_state"), r.getString("manifest_sha256"),
            r.getString("build_version")),
        organisation, book);
  }

  private interface RowMapper<T> {
    T map(ResultSet row) throws SQLException;
  }

  private static UUID uuid(ResultSet row, String column) throws SQLException {
    return row.getObject(column, UUID.class);
  }

  private static <T> Optional<T> one(Connection c, String sql, RowMapper<T> mapper, Object... values)
      throws SQLException {
    List<T> rows = many(c, sql, mapper, values);
    if (rows.size() > 1) {
      throw new IllegalStateException("Expected at most one row, found " + rows.size());
    }
    return rows.stream().findFirst();
  }

  private static <T> List<T> many(Connection c, String sql, RowMapper<T> mapper, Object... values)
      throws SQLException {
    try (PreparedStatement s = c.prepareStatement(sql)) {
      bind(s, values);
      try (ResultSet r = s.executeQuery()) {
        List<T> rows = new ArrayList<>();
        while (r.next()) {
          rows.add(mapper.map(r));
        }
        return rows;
      }
    }
  }

  private static void execute(Connection c, String sql, Object... values) throws SQLException {
    try (PreparedStatement s = c.prepareStatement(sql)) {
      bind(s, values);
      s.executeUpdate();
    }
  }

  private static void bind(PreparedStatement s, Object... values) throws SQLException {
    for (int i = 0; i < values.length; i++) {
      s.setObject(i + 1, values[i]);
    }
  }
}
