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
    JsonNode root = StrictJson.parse(content);
    requireOnly(root, Set.of("calendar_id", "version", "source", "zone", "fx_fixing_zone", "sessions", "closures"),
        "calendar");
    Map<LocalDate, LocalTime> closes = new HashMap<>();
    for (JsonNode session : array(root, "sessions", "calendar")) {
      requireOnly(session, Set.of("date", "close"), "session");
      LocalDate day = date(session, "date", "session");
      require(closes.put(day, time(text(session, "close", "session"), "Session close")) == null, "Calendar repeats " + day);
    }
    Set<LocalDate> closures = new HashSet<>();
    for (JsonNode closure : array(root, "closures", "calendar")) {
      require(closure.isTextual(), "Calendar closures must be date strings");
      closures.add(Formats.date(closure.textValue(), "Calendar closure"));
    }
    return new TradingCalendar(text(root, "calendar_id", "calendar"), text(root, "version", "calendar"),
        text(root, "source", "calendar"), zone(root, "zone", "calendar"), zone(root, "fx_fixing_zone", "calendar"), closes, closures);
  }

  static LocalTime time(String value, String what) {
    require(value.matches("[0-9]{2}:[0-9]{2}"), what + " must be HH:MM");
    try {
      return LocalTime.parse(value);
    } catch (DateTimeException e) {
      throw new InvalidInputException(what + " is not a real time");
    }
  }

  static ZoneId zone(JsonNode root, String field, String where) {
    String name = text(root, field, where);
    // A fixed offset such as -05:00 would be wrong for half the year.
    require(ZoneId.getAvailableZoneIds().contains(name), where + "." + field + " is not a named time zone");
    return ZoneId.of(name);
  }
}
