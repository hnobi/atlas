package atlas.domain;

import java.math.BigDecimal;
import java.util.List;

/** The part of a book that is in one currency. Its cash is replayed by itself, so no other currency can cover it. */
public record CurrencyBook(Currency currency, BigDecimal openingCash, List<Instrument> instruments, List<Event> events) {
  public CurrencyBook {
    instruments = List.copyOf(instruments);
    events = List.copyOf(events);
  }
}
