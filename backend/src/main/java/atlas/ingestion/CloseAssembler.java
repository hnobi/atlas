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
import atlas.domain.Money;
import atlas.domain.QuotationUnit;
import atlas.domain.Quote;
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
import java.util.Set;
import java.util.TreeSet;

/** Turns an accepted batch set into calculator input. Every cell read here has already been validated. */
public final class CloseAssembler {
  private static final BigDecimal NONE = BigDecimal.ZERO;

  private record TimedEvents(Instant at, long sequence, List<Event> events) {}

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

  /** For a method with FX policies. Each currency gets its own cash, shares and events. */
  public static CurrencyValuation currencies(ValidationResult set, Book book) {
    CloseAssembler files = new CloseAssembler(set);
    FxPolicies policies = Objects.requireNonNull(set.fxPolicies());
    Set<Currency> currencies = new TreeSet<>(Currency.ORDER);
    currencies.addAll(book.openingCash().keySet());
    book.instruments().forEach(i -> currencies.add(i.currency()));
    book.events().forEach(e -> currencies.add(e.currency()));
    return CurrencyValuation.calculate(currencies.stream().map(c -> new CurrencyBook(c, book.openingCash().get(c),
            set.mandate().overdrafts().getOrDefault(c, NONE),
            book.instruments().stream().filter(i -> i.currency().equals(c)).toList(),
            book.events().stream().filter(e -> e.currency().equals(c)).toList())).toList(),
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
        case Event.Exchange x -> { }
        case Event.Trade t -> openingUnits.putIfAbsent(t.instrumentId(), NONE);
        case Event.Income i -> openingUnits.putIfAbsent(i.instrumentId(), NONE);
        case Event.CashEntry e -> {
          if (e.instrumentId() != null) {
            openingUnits.putIfAbsent(e.instrumentId(), NONE);
          }
        }
      }
    }
    Map<String, Money> openingPrices = prices(opening);
    Map<String, Money> closingPrices = prices(closing);
    List<Instrument> instruments = new ArrayList<>();
    openingUnits.forEach((id, units) ->
        instruments.add(new Instrument(id, closingPrices.get(id).currency(), units, openingPrices.get(id).amount(),
            closingPrices.get(id).amount())));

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
        .map(row -> new TimedEvents(Formats.instant(row.values().get("occurred_at"), "occurred_at"),
            Long.parseLong(row.values().get("sequence")), events(row)))
        .filter(e -> e.at().isAfter(from) && !e.at().isAfter(to))
        .sorted(Comparator.comparing(TimedEvents::at).thenComparingLong(TimedEvents::sequence))
        .flatMap(e -> e.events().stream())
        .toList();
  }

  /**
   * One event, or several with one ID if another currency takes part. What the broker converted then covers a payment
   * before it is made, because both happened at once.
   */
  private static List<Event> events(BatchRow row) {
    Map<String, String> v = row.values();
    String id = v.get("event_id");
    String instrument = v.get("instrument_id");
    String type = v.get("type");
    Currency currency = new Currency(v.getOrDefault("currency", "USD"));
    Event.Exchange other = v.getOrDefault("other_amount", "").isEmpty() ? null
        : new Event.Exchange(id, new Currency(v.get("other_currency")), decimal(row, "other_amount"), NONE);
    if (type.equals("CONVERSION")) {
      return List.of(new Event.Exchange(id, currency, decimal(row, "amount"),
          v.get("fee").isEmpty() ? NONE : decimal(row, "fee")), Objects.requireNonNull(other));
    }
    Event event = switch (type) {
      case "FLOW" -> new Event.Flow(id, currency, decimal(row, "amount"));
      case "TRADE" -> new Event.Trade(id, currency, instrument, decimal(row, "units"), decimal(row, "price"), decimal(row, "fee"));
      case "INCOME" -> new Event.Income(id, currency, instrument, decimal(row, "amount"));
      case "FEE", "TAX", "INTEREST" -> new Event.CashEntry(Event.CashEntry.Kind.valueOf(type), id, currency,
          instrument.isEmpty() ? null : instrument, decimal(row, "amount"));
      default -> throw new IllegalStateException("Validation accepted event type " + type);
    };
    if (other == null) {
      return List.of(event);
    }
    BigDecimal toCash = type.equals("TRADE")
        ? decimal(row, "units").multiply(decimal(row, "price")).add(decimal(row, "fee")).negate() : decimal(row, "amount");
    Event.Exchange own = new Event.Exchange(id, currency, toCash.negate(), NONE);
    return toCash.signum() < 0 ? List.of(own, event, other) : List.of(event, own, other);
  }

  private FxFix fx(LocalDate session) {
    Map<String, BigDecimal> rates = column(Role.FX, session, "quote_ccy", "rate");
    return new FxFix(rates.get("USD"), rates.get("GBP"));
  }

  private Map<Currency, BigDecimal> cash(Role role, LocalDate session) {
    Map<Currency, BigDecimal> cash = new HashMap<>();
    rows(role, session).forEach(row -> cash.put(new Currency(row.values().get("currency")), decimal(row, "amount")));
    return cash;
  }

  private ExternalValuation valuation(LocalDate session) {
    if (set.mandate().profile() != Mandate.Profile.FULL) {
      return null;
    }
    BatchRow row = rows(Role.EXTERNAL_VALUATION, session).getFirst();
    return new ExternalValuation(
        decimal(row, "book_value_gbp"), decimal(row, "net_flow_gbp"), decimal(row, "pnl_gbp"));
  }

  /** The one place where a quoted price becomes money, such as 250 pence 2.50 pounds. */
  private Map<String, Money> prices(LocalDate session) {
    Map<String, Money> prices = new HashMap<>();
    rows(Role.PRICES, session).forEach(row -> prices.put(row.values().get("instrument_id"),
        new Quote(decimal(row, "raw_close"), QuotationUnit.named(row.values().get("currency"))).toPrice()));
    return prices;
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
