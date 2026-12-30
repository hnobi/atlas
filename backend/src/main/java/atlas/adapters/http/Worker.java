package atlas.adapters.http;

import atlas.application.RunService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Calculates waiting runs in the background. Other processes may work on the same queue. */
final class Worker {
  private static final Logger LOG = LoggerFactory.getLogger(Worker.class);
  private static final long PAUSE_MILLIS = 500;

  private final RunService runs;
  private final Thread thread = new Thread(this::loop, "atlas-worker");
  private volatile boolean stopping;

  Worker(RunService runs) {
    this.runs = runs;
  }

  void start() {
    thread.start();
  }

  private void loop() {
    String name = "server-" + ProcessHandle.current().pid();
    while (!stopping) {
      try {
        for (RunService.Processed p : runs.work(name)) {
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

  /** Lets a calculation in progress finish. If it cannot, its lease ends and another worker takes the job. */
  void stop() throws InterruptedException {
    stopping = true;
    thread.join(10_000);
  }
}
