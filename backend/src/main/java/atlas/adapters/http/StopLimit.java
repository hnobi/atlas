package atlas.adapters.http;

import java.util.concurrent.TimeUnit;

/**
 * Hosting platforms kill a process ten seconds after asking it to stop. Requests, the worker and the schedule are
 * all told at once and share this time, and what is left is for closing connections.
 */
final class StopLimit {
  static final long REQUEST_SECONDS = 4;
  private static final long TOTAL_SECONDS = 6;

  private boolean begun;
  private long end;

  synchronized void begin() {
    begun = true;
    end = System.nanoTime() + TimeUnit.SECONDS.toNanos(TOTAL_SECONDS);
  }

  /**
   * At least 1, because a thread that is joined for 0 is waited for without limit. After a start that failed nobody
   * has begun the time, so the first to ask does.
   */
  synchronized long millisLeft() {
    if (!begun) {
      begin();
    }
    return Math.max(1, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()));
  }
}
