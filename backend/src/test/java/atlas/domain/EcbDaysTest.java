package atlas.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class EcbDaysTest {
  @ParameterizedTest
  @ValueSource(strings = {"2002-03-31", "2008-03-23", "2011-04-24", "2019-04-21", "2024-03-31", "2025-04-20", "2026-04-05",
      "2027-03-28", "2038-04-25"})
  void goodFridayAndEasterMondayAreClosedAndTheirNeighboursAreNot(LocalDate easter) {
    assertFalse(EcbDays.closed(easter.minusDays(3)));
    assertTrue(EcbDays.closed(easter.minusDays(2)));
    assertTrue(EcbDays.closed(easter.plusDays(1)));
    assertFalse(EcbDays.closed(easter.plusDays(2)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"2025-01-01", "2025-05-01", "2025-12-25", "2025-12-26", "2025-01-04", "2025-01-05"})
  void fixedDaysAndWeekendsAreClosed(LocalDate day) {
    assertTrue(EcbDays.closed(day));
  }

  /** The recorded answer has rates for the first two, and the others are holidays elsewhere. */
  @ParameterizedTest
  @ValueSource(strings = {"2024-12-24", "2024-12-31", "2025-05-29", "2025-07-04", "2025-10-03"})
  void otherHolidaysAreNot(LocalDate day) {
    assertFalse(EcbDays.closed(day));
  }

  @ParameterizedTest
  @CsvSource({
      "2025-01-03T15:14:59Z, 2025-01-02", // Winter: 16:15 in Frankfurt is 15:15 UTC.
      "2025-01-03T15:15:00Z, 2025-01-03",
      "2025-07-03T14:14:59Z, 2025-07-02", // Summer.
      "2025-07-03T14:15:00Z, 2025-07-03",
      "2025-01-05T20:00:00Z, 2025-01-03", // Sunday.
      "2025-01-01T20:00:00Z, 2024-12-31",
      "2025-04-21T20:00:00Z, 2025-04-17", // Easter Monday.
      "2025-01-02T23:30:00Z, 2025-01-02"}) // Already the next day in Frankfurt.
  void theLatestDayIsTheLastOneWhoseRatesAreOut(Instant now, LocalDate day) {
    assertEquals(day, EcbDays.latest(now));
  }

  @Test
  void aRateIsLateAnHourAfterItsUsualTime() {
    assertEquals(Instant.parse("2025-01-03T16:00:00Z"), EcbDays.lateFrom(LocalDate.parse("2025-01-03")));
    assertEquals(Instant.parse("2025-07-03T15:00:00Z"), EcbDays.lateFrom(LocalDate.parse("2025-07-03")));
  }
}
