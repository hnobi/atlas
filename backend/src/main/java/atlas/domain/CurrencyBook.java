package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The part of a book that is in one currency. Its cash is replayed by itself, so no other currency can cover it. The
 * opening cash is null if no balance is stated. Cash may go below zero by the overdraft.
 */
public record CurrencyBook(Currency currency, @Nullable BigDecimal openingCash, BigDecimal overdraft,
    List<Instrument> instruments, List<Event> events) {
  public CurrencyBook {
    instruments = List.copyOf(instruments);
    events = List.copyOf(events);
    require(overdraft.signum() >= 0, "The overdraft in " + currency + " is negative");
    for (Instrument i : instruments) {
      require(i.currency().equals(currency), i.id() + " is in " + i.currency() + " and not in " + currency);
    }
    for (Event e : events) {
      require(e.currency().equals(currency), "Event " + e.id() + " is in " + e.currency() + " and not in " + currency);
    }
  }

  public CurrencyBook(Currency currency, BigDecimal openingCash, List<Instrument> instruments, List<Event> events) {
    this(currency, openingCash, BigDecimal.ZERO, instruments, events);
  }

  /** Shares in a currency do not make a cash balance in it. An opening row or an event does. */
  boolean hasCash() {
    return openingCash != null || !events.isEmpty();
  }
}
