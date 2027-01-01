package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;

import atlas.adapters.RunStore.BookKey;
import atlas.integration.Mapping;
import atlas.integration.Reading;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** SQL for mappings and for what they made of each export. */
public final class MappingStore {
  /** One version. The activation is null if nobody has activated this version. */
  public record Entry(long id, Mapping mapping, String sha256, String editedBy, @Nullable String activatedBy,
      @Nullable String evidence, @Nullable Instant activatedAt, boolean active, Instant editedAt) {}

  private static final String ENTRIES = """
      select v.id, v.sha256, v.edited_by, v.edited_at, f.content, a.activated_by, a.evidence, a.activated_at,
        v.id is not distinct from (select k.mapping_version_id from mapping_activation k
          join mapping_version w on w.id = k.mapping_version_id
          where w.organisation_id = v.organisation_id and w.name = v.name order by k.id desc limit 1) as active
      from mapping_version v
      join source_file f on f.organisation_id = v.organisation_id and f.sha256 = v.sha256
      left join lateral (select * from mapping_activation where mapping_version_id = v.id
        order by id desc limit 1) a on true
      where v.organisation_id = ?""";

  private MappingStore() {}

  /** Every version of every mapping, by name and with the latest version first. */
  public static List<Entry> all(Connection c, UUID organisation) throws SQLException {
    return many(c, ENTRIES + " order by v.name, v.id desc", r -> {
      OffsetDateTime at = r.getObject("activated_at", OffsetDateTime.class);
      return new Entry(r.getLong("id"), Mapping.read(new SourceFile(r.getBytes("content"), r.getString("sha256"))),
          r.getString("sha256"), r.getString("edited_by"), r.getString("activated_by"), r.getString("evidence"),
          at == null ? null : at.toInstant(), r.getBoolean("active"),
          r.getObject("edited_at", OffsetDateTime.class).toInstant());
    }, organisation);
  }

  /** Two people may save or activate at once. The second waits, and then sees what the first did. */
  public static void lock(Connection c, UUID organisation) throws SQLException {
    one(c, "select pg_advisory_xact_lock(hashtextextended('mapping ' || ?, 0))", r -> true, organisation.toString());
  }

  public static int savedSince(Connection c, UUID organisation, String person, Instant since) throws SQLException {
    return one(c, "select count(*) as n from mapping_version where organisation_id = ? and edited_by = ? and edited_at > ?",
        r -> r.getInt("n"), organisation, person, since.atOffset(ZoneOffset.UTC)).orElseThrow();
  }

  /** The source has to be registered. */
  public static void insert(Connection c, UUID organisation, Mapping mapping, SourceFile file, String editedBy)
      throws SQLException {
    RunStore.storeFiles(c, organisation, file, Map.of());
    execute(c, """
        insert into mapping_version (organisation_id, source_id, name, version, role, sha256, edited_by)
        select organisation_id, id, ?, ?, ?, ?, ? from source where organisation_id = ? and lower(name) = lower(?)""",
        mapping.name(), mapping.version(), mapping.role().name(), file.sha256(), editedBy, organisation,
        mapping.source());
  }

  public static void activate(Connection c, UUID organisation, Entry entry, String activatedBy, String evidence)
      throws SQLException {
    execute(c, "insert into mapping_activation (organisation_id, mapping_version_id, edited_by, activated_by, evidence) "
        + "values (?, ?, ?, ?, ?)", organisation, entry.id(), entry.editedBy(), activatedBy, evidence);
  }

  /** Keeps what was made of an export. A canonical file is only stored if every row could be read. */
  public static void record(Connection c, BookKey book, UUID rawFile, Entry entry, Reading reading, long instrumentsAsOf)
      throws SQLException {
    int rejected = reading.rejected().size();
    if (rejected == 0) {
      RunStore.storeFiles(c, book.organisationId(), reading.result(), Map.of());
    }
    long id = one(c, "insert into lineage (organisation_id, raw_file_id, mapping_version_id, sha256, rows_sent, "
        + "rows_rejected, origins, instruments_as_of) values (?, ?, ?, ?, ?, ?, ?, ?) returning id",
        r -> r.getLong("id"), book.organisationId(), rawFile, entry.id(),
        rejected == 0 ? reading.result().sha256() : null, reading.dataRows(), rejected,
        c.createArrayOf("integer", reading.origins().toArray()), instrumentsAsOf).orElseThrow();
    InstrumentStore.record(c, book.organisationId(), id, reading);
  }

  public static List<Integer> origins(Connection c, UUID rawFile) throws SQLException {
    return one(c, "select origins from lineage where raw_file_id = ? order by id desc limit 1",
        r -> List.of((Integer[]) r.getArray("origins").getArray()), rawFile).orElseThrow();
  }

  /** The row of an export that a canonical row was made from. The same export read twice gives the same answer. */
  public static Optional<Integer> origin(Connection c, UUID bookId, String original, String mapping, String canonical,
      int row) throws SQLException {
    return one(c, """
        select l.origins[?] as origin from lineage l
        join raw_file f on f.id = l.raw_file_id
        join mapping_version v on v.id = l.mapping_version_id
        where f.book_id = ? and f.sha256 = ? and v.sha256 = ? and l.sha256 = ? limit 1""",
        r -> Optional.ofNullable(r.getObject("origin", Integer.class)), row, bookId, original, mapping, canonical)
        .flatMap(o -> o);
  }

  /** Stored bytes by their checksum. */
  public static Optional<SourceFile> content(Connection c, UUID organisation, String sha256) throws SQLException {
    return one(c, "select content from source_file where organisation_id = ? and sha256 = ?",
        r -> new SourceFile(r.getBytes("content"), sha256), organisation, sha256);
  }
}
