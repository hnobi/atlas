package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;
import static atlas.ingestion.StrictJson.array;
import static atlas.ingestion.StrictJson.date;
import static atlas.ingestion.StrictJson.instant;
import static atlas.ingestion.StrictJson.requireOnly;
import static atlas.ingestion.StrictJson.text;

import atlas.domain.Currency;
import atlas.domain.InvalidInputException;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One version of the rule which exchange rates count for a book. Nothing in it has a default, because each is a
 * decision of the firm. See docs/spec/18-fx-policy.md.
 */
public record FxPolicy(
    String id,
    String version,
    String source,
    String organisation,
    String book,
    LocalDate effectiveFrom,
    Instant recordedAt,
    Currency baseCurrency,
    String producingSystem,
    String fixing,
    RateType rateType,
    Currency quoteBase,
    LocalTime fixingTime,
    ZoneId fixingZone,
    Duration window,
    Duration lateAfter,
    @Nullable Integer maxCarryDays,
    LocalDate calendarFrom,
    LocalDate calendarTo,
    Set<LocalDate> closures) {

  /** What the firm says its rates are. The files do not say it, so nothing can check it. */
  public enum RateType { REFERENCE, MID, BID, ASK }

  private static final String WHERE = "fx_policy";
  private static final Set<String> FIELDS = Set.of("fx_policy_id", "version", "source", "organisation", "book",
      "effective_from", "recorded_at", "base_currency", "producing_system", "fixing", "rate_type", "quote_base",
      "fixing_time", "fixing_zone", "window_minutes", "late_after_hours", "no_fixing", "max_carry_days",
      "fixing_calendar");

  public FxPolicy {
    closures = Set.copyOf(closures);
  }

  public static FxPolicy read(byte[] content) {
    JsonNode root = StrictJson.parse(content);
    requireOnly(root, FIELDS, WHERE);
    boolean carries = switch (text(root, "no_fixing", WHERE)) {
      case "REFUSE" -> false;
      case "CARRY_PREVIOUS" -> true;
      default -> throw new InvalidInputException(WHERE + ".no_fixing must be REFUSE or CARRY_PREVIOUS");
    };
    require(root.has("max_carry_days") == carries,
        WHERE + ".max_carry_days is required with CARRY_PREVIOUS and not allowed otherwise");
    JsonNode calendar = root.get("fixing_calendar");
    String dates = WHERE + ".fixing_calendar";
    requireOnly(calendar, Set.of("from", "to", "closures"), dates);
    LocalDate from = date(calendar, "from", dates);
    LocalDate to = date(calendar, "to", dates);
    require(!to.isBefore(from), dates + " ends before it starts");
    Set<LocalDate> closures = new HashSet<>();
    for (JsonNode closure : array(calendar, "closures", dates)) {
      require(closure.isTextual(), dates + ".closures must be date strings");
      LocalDate day = Formats.date(closure.textValue(), dates + ".closures");
      // One outside would do nothing, while whoever wrote it believes that it does.
      require(!day.isBefore(from) && !day.isAfter(to) && closures.add(day),
          dates + ".closures must be different dates within the calendar");
    }
    return new FxPolicy(label(root, "fx_policy_id"), label(root, "version"), label(root, "source"),
        label(root, "organisation"), label(root, "book"), date(root, "effective_from", WHERE),
        instant(root, "recorded_at", WHERE), new Currency(text(root, "base_currency", WHERE)),
        label(root, "producing_system"), label(root, "fixing"), rateType(text(root, "rate_type", WHERE)),
        new Currency(text(root, "quote_base", WHERE)), CalendarReader.time(text(root, "fixing_time", WHERE), "fixing_time"),
        CalendarReader.zone(root, "fixing_zone", WHERE), Duration.ofMinutes(number(root, "window_minutes", 0, 60)),
        Duration.ofHours(number(root, "late_after_hours", 1, 999)),
        carries ? number(root, "max_carry_days", 1, 31) : null, from, to, closures);
  }

  /**
   * The day whose rates a session uses: the session itself or, if nothing is fixed on it, the last day before it with a
   * fixing. Refuses if the policy allows none.
   */
  public LocalDate fixingDay(LocalDate session) {
    LocalDate day = session;
    while (isCovered(day) && isClosed(day)) {
      day = day.minusDays(1);
    }
    require(isCovered(session) && isCovered(day), "The fixing calendar of this FX policy, " + calendarFrom + " to "
        + calendarTo + ", does not say which rates count on " + session);
    if (!day.equals(session)) {
      require(maxCarryDays != null, "Nothing is fixed on " + session + ", and the FX policy carries no rate");
      long age = ChronoUnit.DAYS.between(day, session);
      require(age <= maxCarryDays, "Nothing is fixed on " + session + ", and the last rate is " + age
          + " days old. The FX policy carries one for at most " + maxCarryDays);
    }
    return day;
  }

  private boolean isCovered(LocalDate day) {
    return !day.isBefore(calendarFrom) && !day.isAfter(calendarTo);
  }

  private boolean isClosed(LocalDate day) {
    return day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY || closures.contains(day);
  }

  boolean isInWindow(Instant observed, LocalDate fixingDay) {
    Instant fixing = fixingDay.atTime(fixingTime).atZone(fixingZone).toInstant();
    return Duration.between(fixing, observed).abs().compareTo(window) <= 0;
  }

  private static RateType rateType(String name) {
    for (RateType type : RateType.values()) {
      if (type.name().equals(name)) {
        return type;
      }
    }
    throw new InvalidInputException(WHERE + ".rate_type must be REFERENCE, MID, BID or ASK");
  }

  private static int number(JsonNode root, String field, int low, int high) {
    JsonNode value = root.get(field);
    require(value != null && value.isInt() && value.intValue() >= low && value.intValue() <= high,
        WHERE + "." + field + " must be a whole number from " + low + " to " + high);
    return value.intValue();
  }

  private static String label(JsonNode root, String field) {
    return requireText(text(root, field, WHERE), WHERE + "." + field);
  }
}
