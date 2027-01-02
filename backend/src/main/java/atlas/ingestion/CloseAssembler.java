package atlas.ingestion;

import atlas.domain.Book;
import atlas.domain.Control;
import atlas.domain.Currency;
import atlas.domain.CurrencyBook;
import atlas.domain.CurrencyValuation;
import atlas.domain.Event;
import atlas.domain.ExternalValuation;
import atlas.domain.FxFix;
import atlas.domain.FxRates;
import atlas.domain.Instrument;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Turns an accepted batch set into calculator input. Every cell read here has already been validated. */
public final class CloseAssembler {
  private static final BigDecimal NONE = BigDecimal.ZERO;

  private record TimedEvent(Instant at, long sequence, Event event) {}

  private final ValidationResult set;

  private CloseAssembler(ValidationResult set) {
    this.set = set;
  }

  public static CloseInput assemble(ValidationResult set) {
    if (!set.accepted()) {
      throw new IllegalArgumentException("Only an accepted batch set can be calculated");
    }
    return new CloseAssembler(set).assemble();
  }

  /** For a method with FX policies. Until files can hold another currency, the whole book is in dollars. */
  public static CurrencyValuation currencies(ValidationResult set, Book book) {
    CloseAssembler files = new CloseAssembler(set);
    FxPolicies policies = Objects.requireNonNull(set.fxPolicies());
    return CurrencyValuation.calculate(
        List.of(new CurrencyBook(Currency.USD, book.openingCash(), book.instruments(), book.events())),
        files.rates(book.start(), policies.opening()), files.rates(book.end(), policies.closing()));
  }

  private FxRates rates(LocalDate session, FxPolicy policy) {
    return new FxRates(session, policy.baseCurrency(), policy.quoteBase(), column(Role.FX, session, "quote_ccy", "rate"));
  }

  private CloseInput assemble() {
    LocalDate opening = set.manifest().openingSession();
    LocalDate closing = set.manifest().closingSession();
    List<Event> events = events(closing);

    // The opening file attests complete coverage, so an instrument first bought today opened at zero.
    // A holding only the control reports is not added: it must surface as a break, not join the ledger.
    Map<String, BigDecimal> openingUnits = units(Role.OPENING_POSITIONS, opening);
    for (Event event : events) {
      switch (event) {
        case Event.Flow f -> { }
        case Event.Trade t -> openingUnits.putIfAbsent(t.instrumentId(), NONE);
        case Event.Income i -> openingUnits.putIfAbsent(i.instrumentId(), NONE);
        case Event.CashEntry e -> {
          if (e.instrumentId() != null) {
            openingUnits.putIfAbsent(e.instrumentId(), NONE);
          }
        }
      }
    }
    Map<String, BigDecimal> openingPrices = column(Role.PRICES, opening, "instrument_id", "raw_close");
    Map<String, BigDecimal> closingPrices = column(Role.PRICES, closing, "instrument_id", "raw_close");
    List<Instrument> instruments = new ArrayList<>();
    openingUnits.forEach((id, units) ->
        instruments.add(new Instrument(id, units, openingPrices.get(id), closingPrices.get(id))));

    Book book = new Book(set.manifest().book(), opening, closing, cash(Role.OPENING_CASH, opening), instruments,
        fx(opening), fx(closing), events);
    Control control =
        new Control(cash(Role.CONTROL_CASH, closing), units(Role.CONTROL_POSITIONS, closing));
    return new CloseInput(book, control, set.mandate().policy(), valuation(closing));
  }

  /** Events in the window, by time and then source sequence. File order carries no meaning. */
  private List<Event> events(LocalDate session) {
    Instant from = set.calendar().closeOf(set.manifest().openingSession());
    Instant to = set.calendar().closeOf(session);
    return rows(Role.ACTIVITY, session).stream()
        .map(CloseAssembler::event)
        .filter(e -> e.at().isAfter(from) && !e.at().isAfter(to))
        .sorted(Comparator.comparing(TimedEvent::at).thenComparingLong(TimedEvent::sequence))
        .map(TimedEvent::event)
        .toList();
  }

  private static TimedEvent event(BatchRow row) {
    String id = row.values().get("event_id");
    String instrument = row.values().get("instrument_id");
    String type = row.values().get("type");
    Event event = switch (type) {
      case "FLOW" -> new Event.Flow(id, decimal(row, "amount"));
      case "TRADE" -> new Event.Trade(id, instrument, decimal(row, "units"), decimal(row, "price"), decimal(row, "fee"));
      case "INCOME" -> new Event.Income(id, instrument, decimal(row, "amount"));
      case "FEE", "TAX", "INTEREST" -> new Event.CashEntry(Event.CashEntry.Kind.valueOf(type), id,
          instrument.isEmpty() ? null : instrument, decimal(row, "amount"));
      default -> throw new IllegalStateException("Validation accepted event type " + type);
    };
    return new TimedEvent(Formats.instant(row.values().get("occurred_at"), "occurred_at"),
        Long.parseLong(row.values().get("sequence")), event);
  }

  private FxFix fx(LocalDate session) {
    Map<String, BigDecimal> rates = column(Role.FX, session, "quote_ccy", "rate");
    return new FxFix(rates.get("USD"), rates.get("GBP"));
  }

  private BigDecimal cash(Role role, LocalDate session) {
    return decimal(rows(role, session).getFirst(), "amount");
  }

  private ExternalValuation valuation(LocalDate session) {
    if (set.mandate().profile() != Mandate.Profile.FULL) {
      return null;
    }
    BatchRow row = rows(Role.EXTERNAL_VALUATION, session).getFirst();
    return new ExternalValuation(
        decimal(row, "book_value_gbp"), decimal(row, "net_flow_gbp"), decimal(row, "pnl_gbp"));
  }

  private Map<String, BigDecimal> units(Role role, LocalDate session) {
    Map<String, BigDecimal> units = new LinkedHashMap<>();
    rows(role, session).forEach(row -> units.put(row.values().get("instrument_id"), decimal(row, "units")));
    return units;
  }

  private Map<String, BigDecimal> column(Role role, LocalDate session, String key, String value) {
    Map<String, BigDecimal> values = new HashMap<>();
    rows(role, session).forEach(row -> values.put(row.values().get(key), decimal(row, value)));
    return values;
  }

  private List<BatchRow> rows(Role role, LocalDate session) {
    return set.batches().stream()
        .filter(b -> b.manifest().role() == role && b.manifest().session().equals(session))
        .findFirst().orElseThrow().rows();
  }

  private static BigDecimal decimal(BatchRow row, String column) {
    return Formats.decimal(row.values().get(column), column);
  }
}
