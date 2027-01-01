package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;

import atlas.domain.InvalidInputException;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.regex.Pattern;

/** The text formats every source must use. Messages never repeat the value, which may be private. */
public final class Formats {
  private static final Pattern DECIMAL = Pattern.compile("[+-]?[0-9]{1,18}(\\.[0-9]{1,12})?");
  private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
  private static final Pattern INSTANT = Pattern.compile(
      "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})");

  private static final int MAX_OFFSET_SECONDS = 14 * 3600;

  private Formats() {}

  public static BigDecimal decimal(String value, String what) {
    require(DECIMAL.matcher(value).matches(),
        what + " must be a decimal with at most 18 integral digits and 12 decimal places");
    return new BigDecimal(value);
  }

  public static LocalDate date(String value, String what) {
    require(DATE.matcher(value).matches(), what + " must be YYYY-MM-DD");
    try {
      LocalDate date = LocalDate.parse(value);
      require(date.getYear() > 0, what + " is not a real date"); // The database has no year 0.
      return date;
    } catch (DateTimeException e) {
      throw new InvalidInputException(what + " is not a real date");
    }
  }

  public static Instant instant(String value, String what) {
    require(INSTANT.matcher(value).matches(), what + " must be a date and time with a UTC offset");
    try {
      OffsetDateTime time = OffsetDateTime.parse(value);
      // No place is further from UTC. Java allows 18 hours, but the database cannot read more than 15:59.
      require(time.getYear() > 0 && Math.abs(time.getOffset().getTotalSeconds()) <= MAX_OFFSET_SECONDS,
          what + " is not a real date and time");
      return time.toInstant();
    } catch (DateTimeException e) {
      throw new InvalidInputException(what + " is not a real date and time");
    }
  }
}
