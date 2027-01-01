package atlas.domain;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.ZoneId;
import java.util.Set;

/**
 * On which days the European Central Bank publishes reference rates, and when. It does on working days around 16:00 in
 * Frankfurt, except when its payment system TARGET is closed. The closing days have been the same since 2002.
 */
public final class EcbDays {
  public static final ZoneId ZONE = ZoneId.of("Europe/Berlin"); // Frankfurt has no zone of its own.
  public static final LocalDate FIRST = LocalDate.of(2002, 1, 1);
  private static final LocalTime ASK = LocalTime.of(16, 15);
  private static final LocalTime LATE = LocalTime.of(17, 0);
  private static final Set<MonthDay> CLOSED =
      Set.of(MonthDay.of(1, 1), MonthDay.of(5, 1), MonthDay.of(12, 25), MonthDay.of(12, 26));

  private EcbDays() {}

  /** True if no rate is published for this day, so that none is missing. */
  public static boolean closed(LocalDate day) {
    LocalDate easter = easter(day.getYear());
    return day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY
        || CLOSED.contains(MonthDay.from(day)) || day.equals(easter.minusDays(2)) || day.equals(easter.plusDays(1));
  }

  /** When it makes sense to ask for the rates of a day. */
  public static Instant askFrom(LocalDate day) {
    return day.atTime(ASK).atZone(ZONE).toInstant();
  }

  /** From when on the rates of a day are late. "Around 16:00" is not a promise. */
  public static Instant lateFrom(LocalDate day) {
    return day.atTime(LATE).atZone(ZONE).toInstant();
  }

  /** The latest day whose rates can be asked for. */
  public static LocalDate latest(Instant now) {
    LocalDate day = LocalDate.ofInstant(now, ZONE);
    while (closed(day) || now.isBefore(askFrom(day))) {
      day = day.minusDays(1);
    }
    return day;
  }

  /** Easter Sunday in the Gregorian calendar, by the rule of Meeus, Jones and Butcher. */
  private static LocalDate easter(int year) {
    int a = year % 19;
    int b = year / 100;
    int c = year % 100;
    int h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30;
    int l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7;
    int m = (a + 11 * h + 22 * l) / 451;
    int n = h + l - 7 * m + 114;
    return LocalDate.of(year, n / 31, n % 31 + 1);
  }
}
