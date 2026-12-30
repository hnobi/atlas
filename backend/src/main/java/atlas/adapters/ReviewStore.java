package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;

import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** SQL for decisions, publications and who read them. Callers own the transaction. */
public final class ReviewStore {
  public record ReviewEvent(UUID id, String action, String actor, String comment, List<String> acknowledged,
      OffsetDateTime decidedAt) {}

  /**
   * The replacement is the newest publication of a later revision, if there is one. A report never changes, but what
   * it rests on may: an earlier session, the policy or the calendar.
   */
  public record Publication(UUID id, UUID organisationId, UUID runId, long position, LocalDate openingSession,
      LocalDate closingSession, int revision, String riskState, String jsonSha256, String htmlSha256,
      String approvedBy, String publishedBy, OffsetDateTime publishedAt, boolean superseded, UUID replacement,
      boolean openingSuperseded, boolean openingRejected, boolean rulesReplaced, boolean sessionRemoved) {
    private Publication checked(Predicate<LocalDate> removed) {
      return new Publication(id, organisationId, runId, position, openingSession, closingSession, revision, riskState,
          jsonSha256, htmlSha256, approvedBy, publishedBy, publishedAt, superseded, replacement,
          openingSuperseded, openingRejected, rulesReplaced, removed.test(closingSession));
    }
  }

  public enum Access { STORED_REPORT, PUBLISHED_JSON, PUBLISHED_HTML }

  /** Takes the parameters of RUNS first, so a report and its run cannot disagree. */
  private static final String PUBLICATIONS = """
      select p.*, r.opening_session, r.closing_session, r.revision, r.risk_state, a.actor as approved_by,
        r.superseded_by is not null as superseded, r.opening_superseded, r.opening_rejected, r.rules_replaced,
        (select q.id from publication q join run n on n.id = q.run_id
          where n.book_id = r.book_id
            and n.closing_session = r.closing_session and n.revision > r.revision
          order by n.revision desc limit 1) as replacement
      from publication p
      join review_event a on a.id = p.approval_id
      join (""" + RunStore.RUNS + ") r on r.id = p.run_id ";

  private static final Sql.RowMapper<Publication> PUBLICATION = r -> new Publication(uuid(r, "id"),
      uuid(r, "organisation_id"), uuid(r, "run_id"), r.getLong("position"),
      r.getObject("opening_session", LocalDate.class), r.getObject("closing_session", LocalDate.class),
      r.getInt("revision"), r.getString("risk_state"), r.getString("json_sha256"), r.getString("html_sha256"),
      r.getString("approved_by"), r.getString("published_by"), r.getObject("published_at", OffsetDateTime.class),
      r.getBoolean("superseded"), uuid(r, "replacement"), r.getBoolean("opening_superseded"),
      r.getBoolean("opening_rejected"), r.getBoolean("rules_replaced"), false);

  private ReviewStore() {}

  /** A decision on an earlier revision of the same session. */
  public record EarlierRejection(UUID id, UUID runId, int revision, String actor, String comment,
      OffsetDateTime decidedAt) {}

  /** What was said when the session was rejected before this revision, if no revision before it was approved since. */
  public static Optional<EarlierRejection> earlierRejection(Connection c, UUID bookId, LocalDate closingSession,
      int revision) throws SQLException {
    return one(c, """
        select * from (select e.*, r.revision from run r join review_event e on e.run_id = r.id
        where r.book_id = ? and r.closing_session = ? and r.revision < ? and e.action in ('REJECT', 'APPROVE')
        order by r.revision desc, e.position desc limit 1) last where action = 'REJECT'""",
        r -> new EarlierRejection(uuid(r, "id"), uuid(r, "run_id"),
            r.getInt("revision"), r.getString("actor"), r.getString("comment"),
            r.getObject("decided_at", OffsetDateTime.class)), bookId, closingSession, revision);
  }

  /** Every decision on a run, oldest first. */
  public static List<ReviewEvent> events(Connection c, UUID runId) throws SQLException {
    return many(c, "select * from review_event where run_id = ? order by position",
        r -> new ReviewEvent(uuid(r, "id"), r.getString("action"), r.getString("actor"), r.getString("comment"),
            List.of((String[]) r.getArray("acknowledged_breaches").getArray()),
            r.getObject("decided_at", OffsetDateTime.class)), runId);
  }

  public static UUID insertEvent(Connection c, UUID organisation, UUID runId, String action, String actor,
      String version, String comment, List<String> acknowledged) throws SQLException {
    UUID id = UUID.randomUUID();
    execute(c, """
        insert into review_event (organisation_id, id, run_id, action, actor, expected_version, comment,
          acknowledged_breaches) values (?, ?, ?, ?, ?, ?, ?, ?)""",
        organisation, id, runId, action, actor, version, comment,
        c.createArrayOf("text", acknowledged.toArray()));
    return id;
  }

  /** Stores both forms and the publication together, so nobody can see one without the other. */
  public static UUID publish(Connection c, UUID organisation, UUID runId, UUID approvalId, int revision,
      SourceFile json, SourceFile html, String actor) throws SQLException {
    UUID id = UUID.randomUUID();
    for (SourceFile file : List.of(json, html)) {
      execute(c, "insert into artifact (organisation_id, sha256, content) values (?, ?, ?) on conflict do nothing",
          organisation, file.sha256(), file.content());
    }
    execute(c, """
        insert into publication (organisation_id, id, run_id, approval_id, approved_revision, json_sha256,
          html_sha256, published_by) values (?, ?, ?, ?, ?, ?, ?, ?)""",
        organisation, id, runId, approvalId, revision, json.sha256(), html.sha256(), actor);
    return id;
  }

  public static Optional<Publication> publicationOf(Connection c, UUID bookId, UUID runId)
      throws SQLException {
    Predicate<LocalDate> removed = ReferenceStore.removedSessions(c, bookId);
    return one(c, PUBLICATIONS + "where p.run_id = ?", PUBLICATION, bookId, RunStore.changed(c, bookId), runId).map(p -> p.checked(removed));
  }

  public static Optional<Publication> publication(Connection c, UUID bookId, UUID runId, UUID id)
      throws SQLException {
    Predicate<LocalDate> removed = ReferenceStore.removedSessions(c, bookId);
    return one(c, PUBLICATIONS + "where p.run_id = ? and p.id = ?", PUBLICATION,
        bookId, RunStore.changed(c, bookId), runId, id).map(p -> p.checked(removed));
  }

  /** Newest first. Before is the position of the last one already seen, or null. */
  public static List<Publication> publications(Connection c, UUID bookId, Long before, int limit)
      throws SQLException {
    Predicate<LocalDate> removed = ReferenceStore.removedSessions(c, bookId);
    return many(c, PUBLICATIONS + "where (?::bigint is null or p.position < ?) "
        + "order by p.position desc limit ?", PUBLICATION, bookId, RunStore.changed(c, bookId), before,
        before, limit)
        .stream().map(p -> p.checked(removed)).toList();
  }

  public static byte[] artifact(Connection c, UUID organisation, String sha256) throws SQLException {
    return one(c, "select content from artifact where organisation_id = ? and sha256 = ?",
        r -> r.getBytes("content"), organisation, sha256).orElseThrow();
  }

  public static void recordAccess(Connection c, UUID organisation, UUID runId, String actor, Access kind)
      throws SQLException {
    execute(c, "insert into report_access (organisation_id, run_id, actor, kind) values (?, ?, ?, ?)",
        organisation, runId, actor, kind.name());
  }
}
