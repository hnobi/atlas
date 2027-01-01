package atlas.adapters;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The job queue. A claim is a lease with a fencing token: once the lease expires another worker may take the
 * job with a higher token, and the first worker's result is then refused.
 */
public final class JobStore {
  public static final int MAX_ATTEMPTS = 3;

  /** The run is missing for a download. */
  public record Claim(long job, @Nullable UUID runId, long token) {}

  /** Which days of rates to download for which organisation. */
  public record Download(Claim claim, UUID organisationId, LocalDate from, LocalDate to) {}

  public interface Write {
    void to(Connection connection) throws SQLException;
  }

  private final Database database;
  private final Duration lease;
  private final Set<Integer> methods;

  /** Takes only runs of these methods. Others wait for a version of Atlas that has theirs. */
  public JobStore(Database database, Duration lease, Set<Integer> methods) {
    this.database = database;
    this.lease = lease;
    this.methods = Set.copyOf(methods);
  }

  /** Takes the oldest ready calculation. A run whose previous session is still pending is not ready. */
  public Optional<Claim> claim(String worker) {
    return database.inTransaction(c -> {
      giveUp(c);
      try (PreparedStatement s = c.prepareStatement("""
          update job set state = 'RUNNING', attempts = attempts + 1, fencing_token = fencing_token + 1,
            worker = ?, lease_until = now() + ? * interval '1 millisecond'
          where queue_position = (
            select j.queue_position from job j
            join run r on r.id = j.run_id
            left join job p on p.run_id = r.previous_run_id
            where (j.state = 'QUEUED' and j.available_at <= now()
                or j.state = 'RUNNING' and j.lease_until < now())
              and r.method = any(?)
              and (p.run_id is null or p.state in ('SUCCEEDED', 'FAILED'))
            order by j.queue_position
            limit 1
            for update of j skip locked)
          returning queue_position, run_id, fencing_token""")) {
        s.setString(1, worker);
        s.setLong(2, lease.toMillis());
        s.setArray(3, c.createArrayOf("smallint", methods.toArray()));
        try (ResultSet r = s.executeQuery()) {
          return r.next()
              ? Optional.of(claim(r))
              : Optional.empty();
        }
      }
    });
  }

  /** Takes the oldest download that is ready. */
  public Optional<Download> claimDownload(String worker) {
    return database.inTransaction(c -> {
      giveUp(c);
      try (PreparedStatement s = c.prepareStatement("""
          update job set state = 'RUNNING', attempts = attempts + 1, fencing_token = fencing_token + 1,
            worker = ?, lease_until = now() + ? * interval '1 millisecond'
          where queue_position = (
            select queue_position from job
            where kind = 'RATES' and (state = 'QUEUED' and available_at <= now()
              or state = 'RUNNING' and lease_until < now())
            order by queue_position
            limit 1
            for update skip locked)
          returning queue_position, run_id, fencing_token, organisation_id, from_day, to_day""")) {
        s.setString(1, worker);
        s.setLong(2, lease.toMillis());
        try (ResultSet r = s.executeQuery()) {
          return r.next()
              ? Optional.of(new Download(claim(r), r.getObject("organisation_id", UUID.class),
                  r.getObject("from_day", LocalDate.class), r.getObject("to_day", LocalDate.class)))
              : Optional.empty();
        }
      }
    });
  }

  private static Claim claim(ResultSet r) throws SQLException {
    return new Claim(r.getLong("queue_position"), r.getObject("run_id", UUID.class), r.getLong("fencing_token"));
  }

  private static void giveUp(Connection c) throws SQLException {
    try (PreparedStatement s = c.prepareStatement("""
        update job set state = 'FAILED', lease_until = null, last_error = 'Lease expired on the last attempt'
        where state = 'RUNNING' and lease_until < now() and attempts >= ?""")) {
      s.setInt(1, MAX_ATTEMPTS);
      s.executeUpdate();
    }
  }

  /** Stores the result and finishes the job together. Returns false, storing nothing, if the claim was lost. */
  public boolean complete(Claim claim, Write result) {
    return database.inTransaction(c -> {
      // Finishing first locks the job row, so the token cannot change before the result is committed.
      if (!release(c, claim, "SUCCEEDED", null)) {
        return false;
      }
      result.to(c);
      return true;
    });
  }

  /** Records an unexpected failure and retries later, with a longer wait each time, up to the limit. */
  public void fail(Claim claim, String error) {
    database.inTransaction(c -> {
      int attempts = attempts(c, claim);
      if (release(c, claim, attempts < MAX_ATTEMPTS ? "QUEUED" : "FAILED", error)) {
        try (PreparedStatement s = c.prepareStatement(
            "update job set available_at = now() + ? * interval '30 seconds' where queue_position = ?")) {
          s.setInt(1, attempts);
          s.setLong(2, claim.job());
          s.executeUpdate();
        }
      }
      return null;
    });
  }

  /** Records a failure that trying again at once would not change. */
  public void refuse(Claim claim, String error) {
    database.inTransaction(c -> release(c, claim, "FAILED", error));
  }

  private static int attempts(Connection c, Claim claim) throws SQLException {
    try (PreparedStatement s = c.prepareStatement("select attempts from job where queue_position = ? for update")) {
      s.setLong(1, claim.job());
      try (ResultSet r = s.executeQuery()) {
        r.next();
        return r.getInt(1);
      }
    }
  }

  private static boolean release(Connection c, Claim claim, String state, String error) throws SQLException {
    try (PreparedStatement s = c.prepareStatement("""
        update job set state = ?, last_error = ?, lease_until = null
        where queue_position = ? and fencing_token = ? and state = 'RUNNING'""")) {
      s.setString(1, state);
      s.setString(2, error);
      s.setLong(3, claim.job());
      s.setLong(4, claim.token());
      return s.executeUpdate() == 1;
    }
  }
}
