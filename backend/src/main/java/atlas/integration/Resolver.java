package atlas.integration;

import static atlas.domain.InvalidInputException.require;

import atlas.domain.InvalidInputException;
import atlas.domain.Securities;
import atlas.domain.Securities.Match;
import atlas.domain.Security.Listing;
import atlas.domain.Security.Name;
import atlas.domain.Security.Scheme;
import atlas.ingestion.Role;
import atlas.integration.Reading.Context;
import atlas.integration.Reading.Unresolved;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Finds the instrument of each row of one export, and keeps which ones it used and what it could not find. */
final class Resolver {
  /** "Still" for a sample that belongs to no session. */
  private static final LocalDate OPEN_END = LocalDate.of(9999, 12, 31);

  private final Mapping mapping;
  private final Context context;
  private final Map<String, Securities.Version> used = new LinkedHashMap<>();
  private final List<Unresolved> unresolved = new ArrayList<>();
  private int number;

  Resolver(Mapping mapping, Context context) {
    this.mapping = mapping;
    this.context = context;
  }

  Resolver at(int number) {
    this.number = number;
    return this;
  }

  List<Securities.Version> used() {
    return List.copyOf(used.values());
  }

  List<Unresolved> unresolved() {
    return unresolved;
  }

  /** The ID of the instrument, or nothing if the export names none. The other cells of the row are made already. */
  String find(Cell.Identified cell, Cell.Row row, Map<String, String> made) {
    String value = row.at(cell.column());
    if (value.isEmpty()) {
      return "";
    }
    String venue = cell.venue() == null ? null : cell.venue().make(row);
    Name name = new Name(cell.scheme(), value, venue == null || venue.isEmpty() ? null : venue,
        cell.scheme() == Scheme.SOURCE_CODE ? mapping.source() : null);
    LocalDate day = day(made);
    require(day != null, "Without the date of the row nobody can say which instrument this was");
    List<Match> found = context.known().find(name, day, day);
    // An export is often made with the names of the day it was made, and not with those of the trade.
    if (found.isEmpty() && mapping.role() == Role.ACTIVITY && context.session() != null && day.isBefore(context.session())) {
      found = context.known().find(name, day, context.session());
    }
    if (found.size() != 1) {
      unresolved.add(new Unresolved(number, name, day, !found.isEmpty()));
      throw new InvalidInputException(found.isEmpty() ? "No confirmed instrument had this name on " + day
          : "Several instruments had this name on " + day);
    }
    Match match = found.getFirst();
    if (mapping.role() == Role.PRICES) {
      Listing primary = match.version().security().primary();
      require(match.name().venue() != null, "This name does not say at which exchange the price was formed");
      require(primary.venue().equals(match.name().venue()), "This price is not from the primary listing of the instrument");
      // Files state what the number counts, so a price in pence has GBX here.
      require(primary.currency().equals(made.get("currency")) || primary.priceUnit().equals(made.get("currency")),
          "This price is not in the currency of the listing");
    }
    used.put(match.version().label(), match.version());
    return match.version().security().id();
  }

  /** Null if the cell that says it is missing or wrong, which has its own cause. */
  private LocalDate day(Map<String, String> made) {
    String text = switch (mapping.role()) {
      case ACTIVITY -> made.getOrDefault("occurred_at", "");
      case INSTRUMENTS -> made.getOrDefault("valid_to", "");
      case PRICES, ACTIONS -> made.getOrDefault("session_date", "");
      default -> made.getOrDefault("as_of", "");
    };
    if (mapping.role() == Role.INSTRUMENTS) {
      LocalDate last = text.isEmpty() ? OPEN_END : LocalDate.parse(text);
      return context.session() != null && context.session().isBefore(last) ? context.session() : last;
    }
    if (text.isEmpty()) {
      return null;
    }
    return mapping.role() == Role.ACTIVITY
        ? OffsetDateTime.parse(text).atZoneSameInstant(context.zone()).toLocalDate() : LocalDate.parse(text);
  }
}
