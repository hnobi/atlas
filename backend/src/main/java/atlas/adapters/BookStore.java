package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;

import atlas.adapters.RunStore.BookKey;
import atlas.adapters.ScheduleStore.Incident;
import atlas.adapters.ScheduleStore.Kind;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;

/** SQL for grants, imports and request receipts. Callers own the transaction. */
public final class BookStore {
  /** A book as one person may see it. */
  public record GrantedBook(
      UUID organisationId, UUID id, String organisation, String name, long revision, Set<String> roles) {
    public BookKey key() {
      return new BookKey(organisationId, id);
    }
  }

  /** One person's use of one key for one kind of request. */
  public record RequestKey(UUID bookId, String actor, String operation, String key) {}

  public record Receipt(String payloadDigest, UUID resultId) {}

  public record StoredManifest(UUID id, boolean repeated, SourceFile manifest, Map<String, SourceFile> files) {}

  /**
   * Where a book stands, from its current runs. A run that is held is not ready. Attention counts the runs someone must act on.
   */
  public record BookStatus(LocalDate lastReadySession, LocalDate latestSession, int attention, int waitingImports,
      int missingSessions, int alerts) {}

  /** An import with the latest run made from it, if any. One of a session that was removed needs nothing. */
  public record ImportEntry(UUID manifestId, LocalDate openingSession, LocalDate closingSession,
      OffsetDateTime knowledgeCutoff, String importedBy, OffsetDateTime receivedAt, UUID runId,
      boolean runSuperseded, String reason, boolean repeated, boolean sessionRemoved) {
    private ImportEntry checked(Predicate<LocalDate> removed) {
      return new ImportEntry(manifestId, openingSession, closingSession, knowledgeCutoff, importedBy, receivedAt,
          runId, runSuperseded, reason, repeated, removed.test(closingSession));
    }
  }

  // Every stored manifest passed the validator, so its dates are known to parse.
  private static final String IMPORTS = """
      select * from (
        select m.id, m.book_id, m.sha256, m.imported_by, m.received_at, m.reason, m.repeated,
          (body ->> 'opening_session')::date as opening_session,
          (body ->> 'closing_session')::date as closing_session,
          (body ->> 'knowledge_cutoff')::timestamptz as knowledge_cutoff, latest.id as run_id,
          exists (select 1 from run later where later.supersedes_id = latest.id) as run_superseded
        from manifest m
        join source_file f on f.organisation_id = m.organisation_id and f.sha256 = m.sha256
        cross join lateral (select convert_from(f.content, 'UTF8')::jsonb as body) j
        left join lateral (select r.id from run r where r.book_id = m.book_id
            and (r.manifest_id = m.id or r.manifest_id is null and not m.repeated and r.manifest_sha256 = m.sha256)
          order by r.revision desc limit 1) latest on true) i
      """;

  // A run from the command line is not linked to an import of the same files, which may have arrived long before.
  private static final String NEWER = "select * from (" + IMPORTS + """
      where book_id = ? and run_id is null) w
      where not exists (select 1 from run r left join manifest m on m.book_id = r.book_id
          and (r.manifest_id = m.id or r.manifest_id is null and not m.repeated and r.manifest_sha256 = m.sha256)
        where r.book_id = w.book_id and r.closing_session = w.closing_session
          and not exists (select 1 from run later where later.supersedes_id = r.id)
          and (r.knowledge_cutoff > w.knowledge_cutoff or r.knowledge_cutoff = w.knowledge_cutoff
            and coalesce(m.received_at, r.recorded_at) >= w.received_at))""";

  private static final Sql.RowMapper<ImportEntry> IMPORT = r -> new ImportEntry(uuid(r, "id"),
      r.getObject("opening_session", LocalDate.class), r.getObject("closing_session", LocalDate.class),
      r.getObject("knowledge_cutoff", OffsetDateTime.class), r.getString("imported_by"),
      r.getObject("received_at", OffsetDateTime.class), uuid(r, "run_id"), r.getBoolean("run_superseded"),
      r.getString("reason"), r.getBoolean("repeated"), false);

  private BookStore() {}

  public static Optional<ImportEntry> importOf(Connection c, UUID bookId, UUID manifestId) throws SQLException {
    Predicate<LocalDate> removed = ReferenceStore.removedSessions(c, bookId);
    return one(c, IMPORTS + "where book_id = ? and id = ?", IMPORT, bookId, manifestId).map(i -> i.checked(removed));
  }

  /** Imports nobody has calculated yet, oldest session first. */
  public static List<ImportEntry> waiting(Connection c, UUID bookId) throws SQLException {
    Predicate<LocalDate> removed = ReferenceStore.removedSessions(c, bookId);
    return many(c, IMPORTS + "where book_id = ? and run_id is null order by closing_session, received_at, id",
        IMPORT, bookId).stream().map(i -> i.checked(removed)).toList();
  }

  /**
   * True if newer files for this session, or for one before it in the book, are waiting to be calculated. Files
   * with a later cutoff than the current run are newer, and with the same cutoff those that arrived later. Those
   * of a session that was removed can never be calculated, so nothing waits for them.
   */
  public static boolean correctionWaiting(Connection c, UUID bookId, LocalDate session) throws SQLException {
    LocalDate first = firstCorrectionWaiting(c, bookId);
    return first != null && !first.isAfter(session);
  }

  private static LocalDate firstCorrectionWaiting(Connection c, UUID bookId) throws SQLException {
    Predicate<LocalDate> removed = ReferenceStore.removedSessions(c, bookId);
    return many(c, "select closing_session from (" + NEWER + ") w "
        + "where closing_session >= (select min(opening_session) from run where book_id = w.book_id) "
        + "order by closing_session", r -> r.getObject("closing_session", LocalDate.class), bookId)
        .stream().filter(removed.negate()).findFirst().orElse(null);
  }

  /** The waiting imports that nothing newer has replaced. */
  public static Set<UUID> newer(Connection c, UUID bookId) throws SQLException {
    return Set.copyOf(many(c, NEWER, r -> uuid(r, "id"), bookId));
  }

  /**
   * Sessions that something opens from but nothing closes on. The book's first opening has no predecessor and
   * is not missing. A late session after the latest one is noticed by the schedule, not here.
   */
  public static List<LocalDate> missingSessions(Connection c, UUID bookId) throws SQLException {
    Predicate<LocalDate> removed = ReferenceStore.removedSessions(c, bookId);
    return many(c, "with pairs as (select opening_session, closing_session from run where book_id = ? "
        + "union select opening_session, closing_session from (" + IMPORTS + "where book_id = ?) w) "
        + "select distinct opening_session from pairs where opening_session > (select min(opening_session) from pairs) "
        + "and opening_session not in (select closing_session from pairs) order by opening_session",
        r -> r.getObject("opening_session", LocalDate.class), bookId, bookId)
        .stream().filter(removed.negate()).toList();
  }

  public static BookStatus status(Connection c, UUID bookId) throws SQLException {
    int waiting = (int) waiting(c, bookId).stream().filter(i -> !i.sessionRemoved()).count();
    LocalDate correction = firstCorrectionWaiting(c, bookId);
    List<Incident> incidents = ScheduleStore.open(c, bookId);
    Set<LocalDate> missing = new HashSet<>(missingSessions(c, bookId));
    incidents.stream().filter(i -> i.kind() == Kind.MISSING_INPUT).forEach(i -> missing.add(i.session()));
    int alerts = (int) incidents.stream().filter(i -> i.kind().alone()).count();
    return one(c, "select max(closing_session) filter (where data_state = 'READY_FOR_REVIEW' and not session_removed "
        + "and not rules_replaced and not opening_superseded "
        + "and not rejected and not opening_rejected and (?::date is null or closing_session < ?)) as ready, "
        + "max(closing_session) filter (where not session_removed) as latest, count(*) filter (where " + RunStore.ATTENTION + " < " + RunStore.WAITING
        + ") as attention from (" + RunStore.RUNS + "where later.id is null) t",
        r -> new BookStatus(r.getObject("ready", LocalDate.class), r.getObject("latest", LocalDate.class),
            r.getInt("attention"), waiting, missing.size(), alerts), correction, correction, bookId, RunStore.changed(c, bookId)).orElseThrow();
  }

  /** Returns false if there is no such book. */
  public static boolean grant(Connection c, String organisation, String book, String subject, String role)
      throws SQLException {
    Optional<BookKey> key = RunStore.lockBook(c, organisation, book);
    if (key.isPresent()) {
      execute(c, """
          insert into book_grant (organisation_id, book_id, subject_id, role) values (?, ?, ?, ?)
          on conflict do nothing""", key.get().organisationId(), key.get().bookId(), subject, role);
    }
    return key.isPresent();
  }

  /** Returns false if there was no such grant. */
  public static boolean revoke(Connection c, String organisation, String book, String subject, String role)
      throws SQLException {
    return execute(c, """
        update book_grant g set revoked_at = now() from book b join organisation o on o.id = b.organisation_id
        where g.book_id = b.id and o.name = ? and b.name = ? and g.subject_id = ? and g.role = ?
          and g.revoked_at is null""", organisation, book, subject, role) > 0;
  }

  public static List<GrantedBook> books(Connection c, String subject) throws SQLException {
    Map<UUID, GrantedBook> books = new LinkedHashMap<>();
    many(c, """
        select b.organisation_id, b.id, o.name as organisation, b.name, b.revision, g.role from book_grant g
        join book b on b.id = g.book_id
        join organisation o on o.id = b.organisation_id
        where g.subject_id = ? and g.revoked_at is null
        order by o.name, b.name, b.id""",
        r -> {
          GrantedBook book = new GrantedBook(uuid(r, "organisation_id"), uuid(r, "id"), r.getString("organisation"),
              r.getString("name"), r.getLong("revision"), new TreeSet<>());
          books.putIfAbsent(book.id(), book);
          return books.get(book.id()).roles().add(r.getString("role"));
        }, subject);
    return List.copyOf(books.values());
  }

  /** Whether the person has the Operations role on every book of the organisation. */
  public static boolean operatesAll(Connection c, UUID organisation, String subject) throws SQLException {
    return one(c, """
        select 1 from book b where b.organisation_id = ? and not exists (select 1 from book_grant g
          where g.book_id = b.id and g.subject_id = ? and g.role = 'OPERATIONS' and g.revoked_at is null) limit 1""",
        r -> true, organisation, subject).isEmpty();
  }

  /** Locks the book until the transaction ends and returns its current revision. */
  public static long lock(Connection c, UUID bookId) throws SQLException {
    return one(c, "select revision from book where id = ? for update", r -> r.getLong("revision"), bookId)
        .orElseThrow();
  }

  public static Optional<Receipt> receipt(Connection c, RequestKey key) throws SQLException {
    return one(c, """
        select payload_digest, result_id from request_receipt
        where book_id = ? and actor = ? and operation = ? and idempotency_key = ?""",
        r -> new Receipt(r.getString("payload_digest"), uuid(r, "result_id")),
        key.bookId(), key.actor(), key.operation(), key.key());
  }

  public static void insertReceipt(Connection c, UUID organisation, RequestKey key, Receipt receipt)
      throws SQLException {
    execute(c, """
        insert into request_receipt (organisation_id, book_id, actor, operation, idempotency_key, payload_digest,
          result_id) values (?, ?, ?, ?, ?, ?, ?)""",
        organisation, key.bookId(), key.actor(), key.operation(), key.key(), receipt.payloadDigest(),
        receipt.resultId());
  }

  /**
   * Returns the earlier import of the same set, unless a run made from it has been replaced since. Then this is
   * a new import. The book must be locked.
   */
  public static UUID storeManifest(
      Connection c, BookKey book, SourceFile manifest, Map<String, SourceFile> files, String importedBy,
      String reason)
      throws SQLException {
    Optional<ImportEntry> latest = one(c, IMPORTS + "where book_id = ? and sha256 = ? "
        + "order by repeated desc, received_at desc, id limit 1", IMPORT, book.bookId(), manifest.sha256());
    if (latest.isPresent() && !latest.get().runSuperseded()) {
      return latest.get().manifestId();
    }
    // The command line stores runs without an import, so those count as well.
    boolean repeated = latest.isPresent() || one(c, "select 1 from run r join run later on later.supersedes_id = r.id "
        + "where r.book_id = ? and r.manifest_sha256 = ? limit 1", r -> true, book.bookId(), manifest.sha256())
        .isPresent();
    UUID id = UUID.randomUUID();
    RunStore.storeFiles(c, book.organisationId(), manifest, files);
    execute(c, "insert into manifest (organisation_id, id, book_id, sha256, imported_by, reason, repeated) "
        + "values (?, ?, ?, ?, ?, ?, ?)",
        book.organisationId(), id, book.bookId(), manifest.sha256(), importedBy, reason, repeated);
    for (Map.Entry<String, SourceFile> file : files.entrySet()) {
      execute(c, "insert into manifest_file (organisation_id, manifest_id, name, sha256) values (?, ?, ?, ?)",
          book.organisationId(), id, file.getKey(), file.getValue().sha256());
    }
    return id;
  }

  /** The organisation that every example in the documentation creates. */
  public static boolean holdsSample(Connection c) throws SQLException {
    return one(c, "select 1 from organisation where name = 'Example organisation'", r -> true).isPresent();
  }

  public static boolean hasManifest(Connection c, UUID bookId, String sha256) throws SQLException {
    return one(c, "select 1 from manifest where book_id = ? and sha256 = ?", r -> true, bookId, sha256).isPresent();
  }

  public static Optional<StoredManifest> manifest(Connection c, UUID bookId, UUID manifestId) throws SQLException {
    Map<String, SourceFile> files = new HashMap<>();
    many(c, """
        select m.name, f.sha256, f.content from manifest_file m
        join source_file f on f.organisation_id = m.organisation_id and f.sha256 = m.sha256
        where m.manifest_id = ?""",
        r -> files.put(r.getString("name"), new SourceFile(r.getBytes("content"), r.getString("sha256"))),
        manifestId);
    return one(c, """
        select m.repeated, f.sha256, f.content from manifest m
        join source_file f on f.organisation_id = m.organisation_id and f.sha256 = m.sha256
        where m.book_id = ? and m.id = ?""",
        r -> new StoredManifest(manifestId, r.getBoolean("repeated"),
            new SourceFile(r.getBytes("content"), r.getString("sha256")), files),
        bookId, manifestId);
  }
}
