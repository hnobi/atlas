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
final class Formats {
  private static final Pattern DECIMAL = Pattern.compile("[+-]?[0-9]{1,18}(\\.[0-9]{1,12})?");
  private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
  private static final Pattern INSTANT = Pattern.compile(
      "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})");

  private Formats() {}

  static BigDecimal decimal(String value, String what) {
    require(DECIMAL.matcher(value).matches(),
        what + " must be a decimal with at most 18 integral digits and 12 decimal places");
    return new BigDecimal(value);
  }

  static LocalDate date(String value, String what) {
    require(DATE.matcher(value).matches(), what + " must be YYYY-MM-DD");
    try {
      return LocalDate.parse(value);
    } catch (DateTimeException e) {
      throw new InvalidInputException(what + " is not a real date");
    }
  }

  static Instant instant(String value, String what) {
    require(INSTANT.matcher(value).matches(), what + " must be a date and time with a UTC offset");
    try {
      return OffsetDateTime.parse(value).toInstant();
    } catch (DateTimeException e) {
      throw new InvalidInputException(what + " is not a real date and time");
    }
  }
}
