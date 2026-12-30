package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;

import atlas.domain.Shocks;
import atlas.domain.StressResult;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** SQL for comments, assignments and scenarios. Callers own the transaction. */
public final class InvestigationStore {
  public record Note(UUID id, String exceptionId, String kind, String actor, String body, String assignee,
      OffsetDateTime recordedAt) {}

  public record Scenario(UUID id, UUID runId, Shocks shocks, StressResult result, String modelVersion,
      String createdBy, OffsetDateTime createdAt) {}

  private InvestigationStore() {}

  /** Everything said about a run's exceptions, oldest first. */
  public static List<Note> notes(Connection c, UUID runId) throws SQLException {
    return many(c, "select * from investigation_event where run_id = ? order by position",
        r -> new Note(uuid(r, "id"), r.getString("exception_id"), r.getString("kind"), r.getString("actor"),
            r.getString("body"), r.getString("assignee"), r.getObject("recorded_at", OffsetDateTime.class)), runId);
  }

  public static UUID comment(Connection c, UUID organisation, UUID runId, String exceptionId, String actor,
      String body) throws SQLException {
    UUID id = UUID.randomUUID();
    execute(c, """
        insert into investigation_event (organisation_id, id, run_id, exception_id, kind, actor, body)
        values (?, ?, ?, ?, 'COMMENT', ?, ?)""", organisation, id, runId, exceptionId, actor, body);
    return id;
  }

  public static UUID assign(Connection c, UUID organisation, UUID runId, String exceptionId, String actor,
      String assignee) throws SQLException {
    UUID id = UUID.randomUUID();
    execute(c, """
        insert into investigation_event (organisation_id, id, run_id, exception_id, kind, actor, assignee)
        values (?, ?, ?, ?, 'ASSIGNMENT', ?, ?)""", organisation, id, runId, exceptionId, actor, assignee);
    return id;
  }

  /** People who can work on a discrepancy: those who investigate, and those who correct the source. */
  public static List<String> assignees(Connection c, UUID bookId) throws SQLException {
    return many(c, """
        select distinct subject_id from book_grant
        where book_id = ? and revoked_at is null and role in ('ANALYST', 'OPERATIONS') order by subject_id""",
        r -> r.getString("subject_id"), bookId);
  }

  public static UUID insertScenario(Connection c, UUID organisation, UUID runId, Shocks shocks,
      StressResult result, String modelVersion, String actor) throws SQLException {
    UUID id = UUID.randomUUID();
    execute(c, """
        insert into scenario (organisation_id, id, run_id, equity_shock, usd_shock, baseline_gbp,
          equity_effect_gbp, currency_effect_gbp, model_version, created_by)
        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        organisation, id, runId, shocks.equity(), shocks.usdInGbp(), result.baselineGbp(),
        result.equityEffectGbp(), result.currencyEffectGbp(), modelVersion, actor);
    return id;
  }

  public static Optional<Scenario> scenario(Connection c, UUID runId, UUID scenarioId) throws SQLException {
    return one(c, "select * from scenario where run_id = ? and id = ?",
        r -> new Scenario(uuid(r, "id"), uuid(r, "run_id"),
            new Shocks(r.getBigDecimal("equity_shock"), r.getBigDecimal("usd_shock")),
            new StressResult(r.getBigDecimal("baseline_gbp"), r.getBigDecimal("equity_effect_gbp"),
                r.getBigDecimal("currency_effect_gbp")),
            r.getString("model_version"), r.getString("created_by"),
            r.getObject("created_at", OffsetDateTime.class)), runId, scenarioId);
  }
}
