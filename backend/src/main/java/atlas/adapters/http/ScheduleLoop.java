package atlas.adapters.http;

import atlas.adapters.Alerts;
import atlas.application.ScheduleService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Checks the schedules while the server runs. */
final class ScheduleLoop {
  private static final Logger LOG = LoggerFactory.getLogger(ScheduleLoop.class);
  private static final long PAUSE_SECONDS = 30;

  private final ScheduleService schedules;
  private final Alerts alerts;
  private final StopLimit limit;
  private final ScheduledExecutorService timer =
      Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "atlas-schedule"));

  ScheduleLoop(ScheduleService schedules, Alerts alerts, StopLimit limit) {
    this.schedules = schedules;
    this.alerts = alerts;
    this.limit = limit;
  }

  void start() {
    timer.scheduleWithFixedDelay(() -> {
      attempt(schedules::check);
      attempt(() -> schedules.announce(alerts)); // Even if a check failed.
    }, 0, PAUSE_SECONDS, TimeUnit.SECONDS);
  }

  /** An exception would end the timer without a word. */
  private static void attempt(Runnable step) {
    try {
      step.run();
    } catch (RuntimeException | Error e) {
      LOG.error("schedule check failed: {}", e.getClass().getName());
    }
  }

  void finish() {
    timer.shutdown();
  }

  void stop() throws InterruptedException {
    finish();
    timer.awaitTermination(limit.millisLeft(), TimeUnit.MILLISECONDS);
  }
}
