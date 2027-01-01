package atlas.domain;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * One version of an exchange calendar. Sessions are listed, never inferred, and every weekday in range
 * must be a session or a stated closure, so a forgotten session cannot make two dates look consecutive.
 */
public record TradingCalendar(
    String id,
    String version,
    String source,
    ZoneId zone,
    ZoneId fxFixingZone,
    Map<LocalDate, LocalTime> closes,
    Set<LocalDate> closures) {
  public TradingCalendar {
    requireText(id, "Calendar id");
    requireText(version, "Calendar version");
    requireText(source, "Calendar source");
    require(!closes.isEmpty(), "Calendar has no sessions");
    NavigableMap<LocalDate, LocalTime> sorted = new TreeMap<>(closes);
    closes = Collections.unmodifiableMap(sorted);
    closures = Set.copyOf(closures);
    for (LocalDate d = sorted.firstKey(); !d.isAfter(sorted.lastKey()); d = d.plusDays(1)) {
      boolean session = closes.containsKey(d);
      boolean closed = closures.contains(d);
      require(!(session && closed), "Calendar lists " + d + " as both a session and a closure");
      boolean weekend = d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY;
      require(session || closed || weekend, "Calendar does not explain " + d);
    }
  }

  /** True if this calendar covers the date and has no session on it. */
  public boolean isNoSession(LocalDate date) {
    if (closes.containsKey(date)) {
      return false;
    }
    NavigableMap<LocalDate, LocalTime> sorted = new TreeMap<>(closes);
    return date.isAfter(sorted.firstKey()) && date.isBefore(sorted.lastKey());
  }

  /** The session before a date, if this calendar covers one. */
  public Optional<LocalDate> before(LocalDate date) {
    return closes.keySet().stream().filter(s -> s.isBefore(date)).max(Comparator.naturalOrder());
  }

  /** The session after a date, if this calendar covers one. */
  public Optional<LocalDate> after(LocalDate date) {
    return closes.keySet().stream().filter(s -> s.isAfter(date)).min(Comparator.naturalOrder());
  }

  /** True if both dates are sessions and no session lies between them. */
  public boolean areConsecutive(LocalDate first, LocalDate second) {
    return closes.containsKey(first)
        && closes.containsKey(second)
        && first.isBefore(second)
        && first.plusDays(1).datesUntil(second).noneMatch(closes::containsKey);
  }

  /** The instant the exchange closes on a session, allowing for daylight saving and early closes. */
  public Instant closeOf(LocalDate session) {
    LocalTime close = closes.get(session);
    require(close != null, session + " is not a trading session");
    return session.atTime(close).atZone(zone).toInstant();
  }
}
