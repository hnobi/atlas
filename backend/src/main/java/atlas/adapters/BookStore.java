package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;

import atlas.adapters.RunStore.BookKey;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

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

  public record StoredManifest(SourceFile manifest, Map<String, SourceFile> files) {}

  private BookStore() {}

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

  /** Returns the earlier import if this book already has the same set. The book must be locked. */
  public static UUID storeManifest(
      Connection c, BookKey book, SourceFile manifest, Map<String, SourceFile> files, String importedBy)
      throws SQLException {
    Optional<UUID> existing = one(c, "select id from manifest where book_id = ? and sha256 = ?",
        r -> uuid(r, "id"), book.bookId(), manifest.sha256());
    if (existing.isPresent()) {
      return existing.get();
    }
    UUID id = UUID.randomUUID();
    RunStore.storeFiles(c, book.organisationId(), manifest, files);
    execute(c, "insert into manifest (organisation_id, id, book_id, sha256, imported_by) values (?, ?, ?, ?, ?)",
        book.organisationId(), id, book.bookId(), manifest.sha256(), importedBy);
    for (Map.Entry<String, SourceFile> file : files.entrySet()) {
      execute(c, "insert into manifest_file (organisation_id, manifest_id, name, sha256) values (?, ?, ?, ?)",
          book.organisationId(), id, file.getKey(), file.getValue().sha256());
    }
    return id;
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
        select f.sha256, f.content from manifest m
        join source_file f on f.organisation_id = m.organisation_id and f.sha256 = m.sha256
        where m.book_id = ? and m.id = ?""",
        r -> new StoredManifest(new SourceFile(r.getBytes("content"), r.getString("sha256")), files),
        bookId, manifestId);
  }
}
