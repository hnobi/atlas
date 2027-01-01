package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;

import atlas.adapters.RunStore.BookKey;
import atlas.ingestion.Role;
import atlas.ingestion.Slot;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** SQL for uploaded files and the sessions they are collected for. The book must be locked for every change. */
public final class WorkspaceStore {
  /** Content that arrived before has the time of its first arrival. */
  public record RawFile(UUID id, String name, String sha256, long size, String uploadedBy, Instant receivedAt,
      @Nullable Instant arrivedBefore) {}

  /**
   * What the source states, and null if it does not. If it does not say that the file is complete, a person may, and
   * answers for that with their name.
   */
  public record Declaration(@Nullable String producingSystem, @Nullable String exportId, @Nullable Instant exportedAt,
      @Nullable Integer rowCount, boolean complete, @Nullable String completeConfirmedBy) {
    public boolean isEnough() {
      return producingSystem != null && (complete || completeConfirmedBy != null);
    }
  }

  /**
   * How an export in another layout was read. Without a checksum some rows were rejected. It is not current any more if
   * another version of the mapping was activated since, or one of an instrument that it found was confirmed. Instruments
   * are the versions it found, and the number is the last confirmation it knew.
   */
  public record Read(String mapping, String source, String mappingSha256, @Nullable String sha256, int rowsSent,
      int rowsRejected, boolean current, long instrumentsAsOf, List<String> instruments) {}

  /** Read is null for a file that arrived with the canonical columns. */
  public record Used(Slot slot, RawFile file, Declaration declaration, @Nullable Read read) {
    public boolean isReady() {
      return declaration.isEnough() && (read == null || read.current() && read.rowsRejected() == 0);
    }

    /** The file that goes into the import. */
    public String canonicalSha256() {
      return read == null ? file.sha256() : read.sha256();
    }
  }

  /** The cutoff and the checksum are those of the last check, and null if anything has changed since. */
  public record Workspace(UUID id, int version, @Nullable Instant cutoff, @Nullable String checkedSha256,
      List<Used> files) {}

  public record Open(LocalDate closingSession, int files) {}

  public record Uploaded(long files, long bytes) {}

  private WorkspaceStore() {}

  public static Optional<Workspace> open(Connection c, UUID bookId, LocalDate closing) throws SQLException {
    record Head(UUID id, int version, Instant cutoff, String checked) {}
    Optional<Head> head = one(c, "select id, version, knowledge_cutoff, checked_sha256 from workspace "
        + "where book_id = ? and closing_session = ? and manifest_id is null",
        r -> new Head(uuid(r, "id"), r.getInt("version"), instant(r, "knowledge_cutoff"), r.getString("checked_sha256")),
        bookId, closing);
    if (head.isEmpty()) {
      return Optional.empty();
    }
    Head h = head.get();
    return Optional.of(new Workspace(h.id(), h.version(), h.cutoff(), h.checked(), many(c, """
        select u.*, f.name, f.sha256, f.size_bytes, f.uploaded_by, f.received_at,
          (select min(e.received_at) from raw_file e where e.book_id = f.book_id and e.sha256 = f.sha256
            and e.received_at < f.received_at) as arrived_before,
          l.sha256 as read_sha256, l.rows_sent, l.rows_rejected, v.name || '/' || v.version as mapping,
          v.sha256 as mapping_sha256, s.name as mapping_source,
          v.id = (select k.mapping_version_id from mapping_activation k join mapping_version w
            on w.id = k.mapping_version_id where w.organisation_id = v.organisation_id and w.name = v.name
            order by k.id desc limit 1) and not exists (select from lineage_instrument i
            join instrument_version old on old.id = i.instrument_version_id
            join instrument_version later on later.instrument_id = old.instrument_id and later.id > old.id
            join instrument_confirmation n on n.instrument_version_id = later.id
            where i.lineage_id = l.id) as is_current,
          l.instruments_as_of, array(select i.code || '/' || w.version from lineage_instrument a
            join instrument_version w on w.id = a.instrument_version_id join instrument i on i.id = w.instrument_id
            where a.lineage_id = l.id order by i.code) as instruments
        from raw_file_use u join raw_file f on f.id = u.raw_file_id
        left join lineage l on l.id = (select max(x.id) from lineage x where x.raw_file_id = f.id)
        left join mapping_version v on v.id = l.mapping_version_id
        left join source s on s.id = v.source_id
        where u.workspace_id = ? and u.removed_at is null""",
        r -> new Used(new Slot(Role.valueOf(r.getString("role")), r.getObject("session", LocalDate.class)),
            new RawFile(uuid(r, "raw_file_id"), r.getString("name"), r.getString("sha256"), r.getLong("size_bytes"),
                r.getString("uploaded_by"), instant(r, "received_at"), instant(r, "arrived_before")),
            new Declaration(r.getString("producing_system"), r.getString("export_id"), instant(r, "exported_at"),
                r.getObject("row_count", Integer.class), r.getBoolean("complete"),
                r.getString("complete_confirmed_by")),
            r.getString("mapping") == null ? null : new Read(r.getString("mapping"), r.getString("mapping_source"),
                r.getString("mapping_sha256"), r.getString("read_sha256"), r.getInt("rows_sent"),
                r.getInt("rows_rejected"), r.getBoolean("is_current"), r.getLong("instruments_as_of"),
                List.of((String[]) r.getArray("instruments").getArray()))), h.id())));
  }

  public static List<Open> all(Connection c, UUID bookId) throws SQLException {
    return many(c, """
        select w.closing_session, count(u.raw_file_id) as files from workspace w
        left join raw_file_use u on u.workspace_id = w.id and u.removed_at is null
        where w.book_id = ? and w.manifest_id is null group by w.closing_session order by w.closing_session""",
        r -> new Open(r.getObject("closing_session", LocalDate.class), r.getInt("files")), bookId);
  }

  /** The last session that anything was imported or calculated for. */
  public static Optional<LocalDate> latestSession(Connection c, UUID bookId) throws SQLException {
    return one(c, """
        select greatest(
          (select max(closing_session) from run where book_id = ?),
          (select max((convert_from(f.content, 'UTF8')::jsonb ->> 'closing_session')::date) from manifest m
            join source_file f on f.organisation_id = m.organisation_id and f.sha256 = m.sha256
            where m.book_id = ?)) as latest""",
        r -> Optional.ofNullable(r.getObject("latest", LocalDate.class)), bookId, bookId).orElseThrow();
  }

  public static UUID create(Connection c, BookKey book, LocalDate closing) throws SQLException {
    UUID id = UUID.randomUUID();
    execute(c, "insert into workspace (organisation_id, id, book_id, closing_session) values (?, ?, ?, ?)",
        book.organisationId(), id, book.bookId(), closing);
    return id;
  }

  /** What one person has uploaded since a time, in all books. */
  public static Uploaded uploaded(Connection c, String person, Instant since) throws SQLException {
    return one(c, "select count(*) as files, coalesce(sum(size_bytes), 0) as bytes from raw_file "
        + "where uploaded_by = ? and received_at > ?",
        r -> new Uploaded(r.getLong("files"), r.getLong("bytes")), person, at(since)).orElseThrow();
  }

  public static UUID store(Connection c, BookKey book, SourceFile file, String name, String person, Instant now)
      throws SQLException {
    UUID id = UUID.randomUUID();
    RunStore.storeFiles(c, book.organisationId(), file, Map.of());
    execute(c, "insert into raw_file (organisation_id, id, book_id, sha256, name, size_bytes, uploaded_by, received_at) "
        + "values (?, ?, ?, ?, ?, ?, ?, ?)", book.organisationId(), id, book.bookId(), file.sha256(), name,
        file.content().length, person, at(now));
    return id;
  }

  public static void use(Connection c, BookKey book, UUID workspace, Slot slot, UUID file, Declaration d)
      throws SQLException {
    execute(c, "insert into raw_file_use (organisation_id, workspace_id, role, session, raw_file_id, producing_system, "
        + "export_id, exported_at, row_count, complete, complete_confirmed_by) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", book.organisationId(),
        workspace, slot.role().name(), slot.session(), file, d.producingSystem(), d.exportId(), at(d.exportedAt()),
        d.rowCount(), d.complete(), d.completeConfirmedBy());
  }

  public static void declare(Connection c, UUID file, Declaration d) throws SQLException {
    execute(c, "update raw_file_use set producing_system = ?, export_id = ?, exported_at = ?, row_count = ?, complete = ?, "
        + "complete_confirmed_by = ? where raw_file_id = ?", d.producingSystem(), d.exportId(), at(d.exportedAt()),
        d.rowCount(), d.complete(), d.completeConfirmedBy(), file);
  }

  /** The file itself stays, because it arrived. */
  public static void remove(Connection c, UUID file) throws SQLException {
    execute(c, "update raw_file_use set removed_at = now() where raw_file_id = ?", file);
  }

  /** Counts a change, which also undoes an earlier check. */
  public static void changed(Connection c, UUID workspace) throws SQLException {
    execute(c, "update workspace set version = version + 1, knowledge_cutoff = null, checked_sha256 = null where id = ?",
        workspace);
  }

  public static void checked(Connection c, UUID workspace, Instant cutoff, String sha256) throws SQLException {
    execute(c, "update workspace set version = version + 1, knowledge_cutoff = ?, checked_sha256 = ? where id = ?",
        at(cutoff), sha256, workspace);
  }

  public static void confirmed(Connection c, UUID workspace, UUID manifest) throws SQLException {
    execute(c, "update workspace set manifest_id = ? where id = ?", manifest, workspace);
  }

  /** The canonical content of every file in a workspace, by checksum. */
  public static Map<String, SourceFile> contents(Connection c, UUID workspace) throws SQLException {
    Map<String, SourceFile> files = new HashMap<>();
    many(c, """
        select s.sha256, s.content from raw_file_use u join raw_file f on f.id = u.raw_file_id
        left join lineage l on l.id = (select max(x.id) from lineage x where x.raw_file_id = f.id)
        join source_file s on s.organisation_id = f.organisation_id
          and s.sha256 = case when l.raw_file_id is null then f.sha256 else l.sha256 end
        where u.workspace_id = ? and u.removed_at is null""",
        r -> files.put(r.getString("sha256"), new SourceFile(r.getBytes("content"), r.getString("sha256"))), workspace);
    return files;
  }

  private static @Nullable OffsetDateTime at(@Nullable Instant time) {
    return time == null ? null : time.atOffset(ZoneOffset.UTC);
  }

  private static @Nullable Instant instant(ResultSet r, String column) throws SQLException {
    OffsetDateTime time = r.getObject(column, OffsetDateTime.class);
    return time == null ? null : time.toInstant();
  }
}
