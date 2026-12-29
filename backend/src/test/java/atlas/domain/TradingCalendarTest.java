package atlas.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TradingCalendarTest {
  private static final LocalTime FOUR = LocalTime.of(16, 0);

  private static LocalDate day(String s) {
    return LocalDate.parse(s);
  }

  private static TradingCalendar calendar(Map<LocalDate, LocalTime> sessions, Set<LocalDate> closures) {
    return new TradingCalendar("XNYS", "1", "test", ZoneId.of("America/New_York"), ZoneId.of("Europe/Berlin"),
        sessions, closures);
  }

  @Test
  void consecutiveMeansNoSessionInBetween() {
    TradingCalendar c = calendar(
        Map.of(day("2025-01-02"), FOUR, day("2025-01-03"), FOUR, day("2025-01-06"), FOUR), Set.of());
    assertTrue(c.areConsecutive(day("2025-01-02"), day("2025-01-03")));
    assertTrue(c.areConsecutive(day("2025-01-03"), day("2025-01-06")), "a weekend is not a gap");
    assertFalse(c.areConsecutive(day("2025-01-02"), day("2025-01-06")));
    assertFalse(c.areConsecutive(day("2025-01-03"), day("2025-01-02")));
    assertFalse(c.areConsecutive(day("2025-01-03"), day("2025-01-04")), "Saturday is not a session");
  }

  @Test
  void closeUsesTheExchangeZoneThroughDaylightSavingAndEarlyCloses() {
    TradingCalendar c = calendar(Map.of(
        day("2025-03-07"), FOUR, day("2025-03-10"), FOUR, day("2025-03-11"), LocalTime.of(13, 0)), Set.of());
    assertEquals(Instant.parse("2025-03-07T21:00:00Z"), c.closeOf(day("2025-03-07")));
    assertEquals(Instant.parse("2025-03-10T20:00:00Z"), c.closeOf(day("2025-03-10"))); // Clocks moved on the 9th.
    assertEquals(Instant.parse("2025-03-11T17:00:00Z"), c.closeOf(day("2025-03-11")));
  }

  @Test
  void anUnexplainedWeekdayIsRefused() {
    Map<LocalDate, LocalTime> sessions = Map.of(day("2025-01-08"), FOUR, day("2025-01-10"), FOUR);
    assertThrows(InvalidInputException.class, () -> calendar(sessions, Set.of()));
    assertTrue(calendar(sessions, Set.of(day("2025-01-09"))).areConsecutive(day("2025-01-08"), day("2025-01-10")));
    assertThrows(InvalidInputException.class, () -> calendar(sessions, Set.of(day("2025-01-09"), day("2025-01-10"))));
    assertThrows(InvalidInputException.class, () -> calendar(Map.of(), Set.of()));
  }
}
