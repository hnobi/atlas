package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import atlas.adapters.Database;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** C2. A worker in its own process is killed in the middle of a job. */
class WorkerRecoveryIT extends DatabaseTestBase {
  /** A lock on one table holds the worker at a known point: reading its inputs, or writing its result. */
  @ParameterizedTest
  @ValueSource(strings = {"source_file", "run_result"})
  void aKilledWorkerLeavesNothingBehindAndTheJobIsFinishedOnce(String heldAt) throws Exception {
    String run = submit(dir);
    try (Connection blocker = Database.from(environment).open(); Statement s = blocker.createStatement()) {
      blocker.setAutoCommit(false);
      s.execute("lock table " + heldAt + " in access exclusive mode");
      Process worker = startWorker();
      try {
        waitUntil("select count(*) from pg_locks where not granted and relation = '" + heldAt + "'::regclass", worker);
        assertEquals(1, count("job where state = 'RUNNING'")); // The history would wait for the lock too.
      } catch (Throwable t) {
        worker.destroyForcibly();
        throw t;
      }
      worker.destroyForcibly(); // SIGKILL: no shutdown hooks, no rollback from the client.
      assertTrue(worker.waitFor(10, TimeUnit.SECONDS));
      blocker.rollback();
    }

    waitUntil("select 1 - count(*) from pg_stat_activity where datname = current_database() "
        + "and pid <> pg_backend_pid()", null);
    assertEquals(0, count("run_result"), "no partial result");
    assertEquals(0, count("holding_result"));
    assertEquals(0, atlas("work").json().get("completed").size(), "the lease still protects the job");

    sql("update job set lease_until = now() - interval '1 second'"); // Stands in for waiting five minutes.
    assertEquals(run, atlas("work").json().get("completed").get(0).get("run_id").asText());
    assertEquals(1, count("run_result"));
    assertEquals("SUCCEEDED", historyOf(run).get("job_state").asText());
    assertEquals(0, atlas("recheck", run).exit());
    assertEquals(close().json(), atlas("show", run).json(), "the same figures as without a crash");
  }

  private Process startWorker() throws Exception {
    ProcessBuilder builder = new ProcessBuilder(List.of(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-cp", System.getProperty("java.class.path"), "atlas.cli.Main", "work"));
    builder.environment().putAll(environment);
    return builder.redirectErrorStream(true).redirectOutput(dir.resolve("worker.log").toFile()).start();
  }

  private void waitUntil(String countsAboveZero, Process running) throws Exception {
    for (int i = 0; i < 200; i++) {
      try (Connection c = Database.from(environment).open(); Statement s = c.createStatement();
          var r = s.executeQuery(countsAboveZero)) {
        r.next();
        if (r.getLong(1) > 0) {
          return;
        }
      }
      assertTrue(running == null || running.isAlive(), "the worker stopped early");
      Thread.sleep(100);
    }
    fail("Timed out: " + countsAboveZero);
  }
}
