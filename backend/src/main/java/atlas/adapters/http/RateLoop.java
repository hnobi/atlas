package atlas.adapters.http;

import atlas.application.RateService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Downloads rates while the server runs. In its own thread, so a slow provider holds up neither runs nor checks. */
final class RateLoop {
  private static final Logger LOG = LoggerFactory.getLogger(RateLoop.class);
  private static final long PAUSE_SECONDS = 30;

  private final RateService rates;
  private final StopLimit limit;
  private final ScheduledExecutorService timer =
      Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "atlas-rates"));

  RateLoop(RateService rates, StopLimit limit) {
    this.rates = rates;
    this.limit = limit;
  }

  void start() {
    timer.scheduleWithFixedDelay(this::once, 0, PAUSE_SECONDS, TimeUnit.SECONDS);
  }

  /** An exception would end the timer without a word. */
  private void once() {
    try {
      for (RateService.Processed p : rates.work("server-" + ProcessHandle.current().pid(), timer::isShutdown)) {
        LOG.info("rates organisation={} from={} to={} error={}", p.organisation(), p.from(), p.to(), p.error());
      }
    } catch (RuntimeException | Error e) {
      LOG.error("downloading rates failed: {}", e.getClass().getName());
    }
  }

  void finish() {
    timer.shutdown();
  }

  /** A download that is still waiting is given up, and done again when its lease ends. */
  void stop() throws InterruptedException {
    finish();
    if (!timer.awaitTermination(limit.millisLeft(), TimeUnit.MILLISECONDS)) {
      timer.shutdownNow();
    }
  }
}
