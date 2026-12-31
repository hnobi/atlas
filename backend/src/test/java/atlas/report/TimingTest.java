package atlas.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TimingTest {
  private static final Instant CUTOFF = Instant.parse("2025-01-04T08:00:00Z");

  @ParameterizedTest
  @CsvSource({
      "PT0S, At the cutoff",
      "PT0.000001S, Less than a second after the cutoff",
      "PT1S, 1 second after the cutoff",
      "PT59.999S, 59 seconds after the cutoff",
      "PT3M, 3 minutes after the cutoff",
      "PT3M20S, 3 minutes 20 seconds after the cutoff",
      "PT1H0M59S, 1 hour after the cutoff",
      "PT23H59M59S, 23 hours 59 minutes after the cutoff",
      "P1DT1H, 1 day 1 hour after the cutoff",
      "P726DT3H4M, 726 days 3 hours after the cutoff",
      "PT-0.5S, Less than a second before the cutoff",
      "PT-3M-20S, 3 minutes 20 seconds before the cutoff"})
  void saysHowLongInWords(Duration delay, String text) {
    Timing timing = new Timing(CUTOFF, CUTOFF.plus(delay), null);
    assertEquals(delay, timing.delay());
    assertEquals(text, timing.delayText());
  }

  @Test
  void aTimeThatWasNotRecordedIsNotMadeUp() {
    Timing timing = new Timing(CUTOFF, null, null);
    assertNull(timing.delay());
    assertNull(timing.delayText());
  }
}
