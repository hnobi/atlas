package atlas.adapters.http;

import atlas.application.RunService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class Worker {
  private static final Logger LOG = LoggerFactory.getLogger(Worker.class);
  private static final long PAUSE_MILLIS = 500;

  private final RunService runs;
  private final Thread thread = new Thread(this::loop, "atlas-worker");
  private final StopLimit limit;
  private volatile boolean stopping;

  Worker(RunService runs, StopLimit limit) {
    this.runs = runs;
    this.limit = limit;
  }

  void start() {
    thread.start();
  }

  private void loop() {
    String name = "server-" + ProcessHandle.current().pid();
    while (!stopping) {
      try {
        for (RunService.Processed p : runs.work(name, () -> stopping)) {
          LOG.info("run={} data={} error={}", p.runId(), p.dataState(), p.error());
        }
        Thread.sleep(PAUSE_MILLIS);
      } catch (InterruptedException e) {
        return;
      } catch (RuntimeException | Error e) {
        // Keep going: the database may come back, and an unfinished job is retried when its lease ends.
        LOG.error("worker failed: {}", e.getClass().getName());
        pause();
      }
    }
  }

  private void pause() {
    try {
      Thread.sleep(PAUSE_MILLIS);
    } catch (InterruptedException e) {
      stopping = true;
    }
  }

  /** Takes no further run. One in hand is finished if there is time, and otherwise done again when its lease ends. */
  void finish() {
    stopping = true;
  }

  void stop() throws InterruptedException {
    finish(); // After a start that failed nobody has said so.
    thread.join(limit.millisLeft());
  }
}
