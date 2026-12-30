package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;
import static atlas.ingestion.StrictJson.array;
import static atlas.ingestion.StrictJson.date;
import static atlas.ingestion.StrictJson.requireOnly;
import static atlas.ingestion.StrictJson.text;

import atlas.domain.InvalidInputException;
import atlas.domain.TradingCalendar;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Reads a supplied calendar file. Atlas has no built-in holidays, so it cannot assume the wrong ones. */
public final class CalendarReader {
  private CalendarReader() {}

  public static TradingCalendar read(byte[] content) {
    JsonNode root = StrictJson.settings(content);
    requireOnly(root, Set.of("calendar_id", "version", "source", "zone", "fx_fixing_zone", "sessions", "closures"),
        "calendar");
    Map<LocalDate, LocalTime> closes = new HashMap<>();
    for (JsonNode session : array(root, "sessions", "calendar")) {
      requireOnly(session, Set.of("date", "close"), "session");
      LocalDate day = date(session, "date", "session");
      require(closes.put(day, time(text(session, "close", "session"))) == null, "Calendar repeats " + day);
    }
    Set<LocalDate> closures = new HashSet<>();
    for (JsonNode closure : array(root, "closures", "calendar")) {
      require(closure.isTextual(), "Calendar closures must be date strings");
      closures.add(Formats.date(closure.textValue(), "Calendar closure"));
    }
    return new TradingCalendar(text(root, "calendar_id", "calendar"), text(root, "version", "calendar"),
        text(root, "source", "calendar"), zone(root, "zone"), zone(root, "fx_fixing_zone"), closes, closures);
  }

  private static LocalTime time(String value) {
    require(value.matches("[0-9]{2}:[0-9]{2}"), "Session close must be HH:MM");
    try {
      return LocalTime.parse(value);
    } catch (DateTimeException e) {
      throw new InvalidInputException("Session close is not a real time");
    }
  }

  private static ZoneId zone(JsonNode root, String field) {
    String name = text(root, field, "calendar");
    // A fixed offset such as -05:00 would be wrong for half the year.
    require(ZoneId.getAvailableZoneIds().contains(name), "calendar." + field + " is not a named time zone");
    return ZoneId.of(name);
  }
}
