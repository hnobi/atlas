package atlas.domain;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Everything needed to compute the expected close. It holds nothing from the control statement. */
public record Book(
    String name,
    LocalDate start,
    LocalDate end,
    Map<Currency, BigDecimal> openingCash,
    List<Instrument> instruments,
    FxFix openingFx,
    FxFix closingFx,
    List<Event> events) {
  /** With one balance, in dollars. */
  public Book(String name, LocalDate start, LocalDate end, BigDecimal openingCash, List<Instrument> instruments,
      FxFix openingFx, FxFix closingFx, List<Event> events) {
    this(name, start, end, Map.of(Currency.USD, openingCash), instruments, openingFx, closingFx, events);
  }

  public Book {
    openingCash = Currency.ordered(openingCash);
    requireText(name, "Book name");
    require(start.isBefore(end), "Start date must be before end date");
    instruments = List.copyOf(instruments);
    events = List.copyOf(events);
    Set<String> ids = new HashSet<>();
    for (Instrument i : instruments) {
      require(ids.add(i.id()), "Duplicate instrument: " + i.id());
    }
  }
}
