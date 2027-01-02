package atlas.report;

import static atlas.domain.Decimals.display;
import static atlas.domain.InvalidInputException.require;

import atlas.domain.Attribution;
import atlas.domain.BaseFigures;
import atlas.domain.Calculation;
import atlas.domain.CloseResult;
import atlas.domain.Concentration;
import atlas.domain.Currency;
import atlas.domain.CurrencyValuation;
import atlas.domain.CurrencyValuation.Local;
import atlas.domain.Decimals;
import atlas.domain.Event;
import atlas.domain.Finding;
import atlas.domain.FxTable;
import atlas.domain.Instrument;
import atlas.domain.Money;
import atlas.domain.QuotationUnit;
import atlas.domain.StressResult;
import atlas.domain.Valuation;
import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchResult;
import atlas.ingestion.BatchRow;
import atlas.ingestion.Role;
import atlas.ingestion.ValidationResult;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Follows each figure of a run back to its source rows. Units and amounts in their own currency are exact, GBP is
 * rounded to pence. For one thread, because files are indexed when they are first needed.
 */
public final class Trace {
  /** Rows count from 1 after the header. Lines count from 1 at the top of the file. */
  public record Source(String file, int row, int line) {}

  /** The calculation and the local amount are in the currency named. The USD amount is left out for any other. */
  public record Line(String label, String calculation, @Nullable String usd, String gbp, List<Source> sources,
      @Nullable String local, String currency) {}

  /** The USD amount is left out for currency, which has none, and if the lines are in several currencies. */
  public record Driver(String name, @Nullable String usd, String gbp) {}

  /**
   * The USD totals of a book that also holds another currency are its GBP totals at the rate of that close, rounded.
   * Rounding is what the displayed drivers miss of the displayed P&L. It is not an unexplained difference.
   */
  public record Bridge(String timeZone, Instant openingClose, Instant closingClose, String openingUsd,
      String openingGbp, String netFlowUsd, String netFlowGbp, List<Driver> drivers,
      String roundingGbp, String residualGbp, String pnlGbp, String closingUsd, String closingGbp,
      String openingBook, String externalValuation) {}

  /** Price and value are in the currency. Those in USD are translated at the closing rates if it is another one. */
  public record Holding(String instrumentId, @Nullable String symbol, String units, String priceUsd,
      String valueUsd, String valueGbp, String weightPct, String localDriversGbp, boolean overLimit, String currency,
      String price, String value) {}

  /** Left out where the file has no row, which is not the same as a stated zero. */
  public record Stated(@Nullable String amount, @Nullable Source source, String file, String producingSystem) {}

  public record CashStep(String eventId, String occurredAt, String type, @Nullable String instrumentId,
      String calculation, String effect, String balance, Source source, String currency) {}

  /** One currency. What a side does not state is left out, which is not the same as zero. */
  public record CashBalance(String currency, Stated opening, @Nullable String expected, Stated reported,
      @Nullable String difference) {}

  /** The amounts beside the balances are those of the first one, where a missing side counts as zero. */
  public record Cash(Stated opening, String expected, Stated reported, String difference, String currency,
      List<CashBalance> balances) {}

  /** The price as quoted with its unit, such as 250 GBX, and as money, such as 2.50 GBP. */
  public record Quote(String price, String observedAt, String availableAt, String sourceId, Source source, String unit,
      String scaledPrice, String currency) {}

  /** One published rate. Both are quoted per euro. */
  public record Rate(LocalDate session, String currency, String perEuro, String observedAt, String availableAt,
      String sourceId, Source source) {}

  public record UnitStep(String eventId, String occurredAt, String type, @Nullable String units,
      @Nullable String price, @Nullable String fee, @Nullable String amount, String unitsAfter, Source source) {}

  public record InstrumentTrace(String instrumentId, @Nullable String symbol, @Nullable String venue,
      Stated opening, @Nullable Quote openingPrice, @Nullable Quote closingPrice, List<Rate> rates, List<UnitStep> steps,
      @Nullable String expected, Stated reported, @Nullable String difference, @Nullable String valueUsd,
      @Nullable String valueGbp, @Nullable String weightPct, @Nullable String localPnlUsd,
      @Nullable String localPnlGbp, @Nullable String value, @Nullable String currency) {}

  /** Weights are fractions, to every digit held, because a breach can be smaller than two decimals show. */
  public record Breach(String instrumentId, String actual, String excess, String excessBps) {}

  public record Risk(String maxWeight, List<Breach> breaches, String equityShock, String usdInGbpShock,
      String baselineGbp, String equityEffectGbp, String currencyEffectGbp, String stressedGbp,
      String changeGbp) {}

  private record Amount(String label, String calculation, Money local, List<Source> sources) {}

  private final ValidationResult set;
  private final CloseResult result;
  private final Calculation calculation;
  private final BaseFigures figures;
  private final FxTable openingFx;
  private final FxTable closingFx;
  private final LocalDate opening;
  private final LocalDate closing;
  private final Map<String, Instrument> instruments = new HashMap<>();
  private final Map<BatchManifest, Map<String, List<BatchRow>>> indexes = new HashMap<>();

  public Trace(ValidationResult set, CloseResult result) {
    this.set = set;
    this.result = result;
    this.calculation = result.calculation();
    this.figures = calculation.figures();
    this.openingFx = result.book().openingFx();
    this.closingFx = result.book().closingFx();
    this.opening = set.manifest().openingSession();
    this.closing = set.manifest().closingSession();
    result.book().instruments().forEach(i -> instruments.putIfAbsent(i.id(), i));
  }

  /** The rows behind one driver, or behind the flows, largest first whatever the sign. */
  public List<Line> lines(String name) {
    if (name.equals("CURRENCY")) {
      return List.of(currencyLine());
    }
    List<Amount> amounts = amounts().get(name);
    require(amounts != null, "driver must be FLOWS, MARKET, EXECUTION, INCOME, INTEREST, FEES, TAXES, CONVERSION or CURRENCY");
    return amounts.stream()
        .sorted(Comparator.comparing((Amount a) -> gbp(a.local()).abs()).reversed().thenComparing(Amount::label))
        .map(a -> new Line(a.label(), a.calculation(), isDollar(a) ? plain(a.local().amount()) : null,
            display(gbp(a.local())), a.sources(), plain(a.local().amount()), a.local().currency().code())).toList();
  }

  private Map<String, List<Amount>> amounts() {
    List<Amount> flows = new ArrayList<>();
    List<Amount> market = new ArrayList<>();
    List<Amount> execution = new ArrayList<>();
    List<Amount> income = new ArrayList<>();
    List<Amount> fees = new ArrayList<>();
    List<Amount> interest = new ArrayList<>();
    List<Amount> taxes = new ArrayList<>();
    List<Amount> conversion = new ArrayList<>();
    for (Instrument i : result.book().instruments()) {
      if (i.openingUnits().signum() != 0) {
        market.add(new Amount(i.id(), plain(i.openingUnits()) + " × (" + plain(i.closingPrice()) + " − "
            + plain(i.openingPrice()) + ")",
            new Money(i.openingUnits().multiply(i.closingPrice().subtract(i.openingPrice())), i.currency()),
            sources(List.of(instrumentRow(Role.OPENING_POSITIONS, opening, i.id()),
                instrumentRow(Role.PRICES, opening, i.id()), instrumentRow(Role.PRICES, closing, i.id())))));
      }
    }
    for (Event event : result.book().events()) {
      Source source = source(event);
      switch (event) {
        case Event.Flow f -> flows.add(new Amount(f.id(), plain(f.amount()), new Money(f.amount(), f.currency()), List.of(source)));
        case Event.Income i ->
            income.add(new Amount(i.id() + " " + i.instrumentId(), plain(i.amount()), new Money(i.amount(), i.currency()), List.of(source)));
        case Event.Trade t -> {
          BigDecimal close = instrument(t.instrumentId()).orElseThrow().closingPrice();
          String label = t.id() + " " + t.instrumentId();
          execution.add(new Amount(label, plain(t.units()) + " × (" + plain(close) + " − " + plain(t.price()) + ")",
              new Money(t.units().multiply(close.subtract(t.price())), t.currency()),
              sources(List.of(Optional.of(source), instrumentRow(Role.PRICES, closing, t.instrumentId())))));
          if (t.fee().signum() != 0) {
            fees.add(new Amount(label, "−" + plain(t.fee()), new Money(t.fee().negate(), t.currency()), List.of(source)));
          }
        }
        case Event.Exchange x -> {
          conversion.add(new Amount(x.id() + " " + x.currency(), plain(x.amount()), new Money(x.amount(), x.currency()),
              List.of(source)));
          if (x.fee().signum() != 0) {
            fees.add(new Amount(x.id(), "−" + plain(x.fee()), new Money(x.fee().negate(), x.currency()), List.of(source)));
          }
        }
        case Event.CashEntry e -> (switch (e.kind()) {
          case FEE -> fees;
          case INTEREST -> interest;
          case TAX -> taxes;
        }).add(new Amount(e.instrumentId() == null ? e.id() : e.id() + " " + e.instrumentId(), plain(e.amount()),
            new Money(e.amount(), e.currency()), List.of(source)));
      }
    }
    return Map.of("FLOWS", flows, "MARKET", market, "EXECUTION", execution, "INCOME", income, "FEES", fees,
        "INTEREST", interest, "TAXES", taxes, "CONVERSION", conversion);
  }

  public Bridge bridge() {
    Map<String, List<Amount>> amounts = amounts();
    Attribution a = figures.attribution();
    List<Driver> drivers = new ArrayList<>(List.of(driver("MARKET", amounts, a.market()),
        driver("EXECUTION", amounts, a.execution()), driver("INCOME", amounts, a.income())));
    // Only if there are any, so a run of method 1, which cannot have them, is explained as it always was.
    if (!amounts.get("INTEREST").isEmpty()) {
      drivers.add(driver("INTEREST", amounts, a.interest()));
    }
    drivers.add(driver("FEES", amounts, a.fees()));
    if (!amounts.get("TAXES").isEmpty()) {
      drivers.add(driver("TAXES", amounts, a.taxes()));
    }
    if (!amounts.get("CONVERSION").isEmpty()) {
      drivers.add(driver("CONVERSION", amounts, a.conversion()));
    }
    drivers.add(new Driver("CURRENCY", null, display(a.currency())));
    BigDecimal shown = drivers.stream().map(d -> new BigDecimal(d.gbp())).reduce(BigDecimal.ZERO, BigDecimal::add);
    return new Bridge(set.calendar().zone().getId(), set.calendar().closeOf(opening), set.calendar().closeOf(closing),
        inDollars(Local::opening, figures.opening(), openingFx), display(figures.opening()),
        inDollars(l -> l.ledger().netFlow(), figures.flow(), closingFx), display(figures.flow()), drivers,
        new BigDecimal(display(a.economicPnl())).subtract(shown).toPlainString(), display(a.residual()),
        display(a.economicPnl()), inDollars(Local::closing, figures.closing(), closingFx), display(figures.closing()),
        result.openingStatus().name(), result.externalStatus().name());
  }

  private Line currencyLine() {
    String text = plain(dollarsOnly(Local::opening)) + " × (" + rate(closingFx.toBase(Currency.USD)) + " − "
        + rate(openingFx.toBase(Currency.USD)) + ") GBP per USD, rates shown to 8 places";
    List<Source> sources = new ArrayList<>();
    for (LocalDate session : List.of(closing, opening)) {
      rows(Role.FX, session).forEach(row -> sources.add(source(Role.FX, session, row)));
    }
    return new Line("Opening book", text, null, display(figures.attribution().currency()), sources, null, "GBP");
  }

  /** The lines must add up to the driver exactly, or the explanation would be of something else. */
  private Driver driver(String name, Map<String, List<Amount>> amounts, BigDecimal gbp) {
    List<Amount> lines = amounts.get(name);
    if (lines.stream().map(a -> gbp(a.local())).reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(gbp) != 0) {
      throw new IllegalStateException("The lines of " + name + " do not add up to it");
    }
    return new Driver(name, lines.stream().allMatch(Trace::isDollar)
        ? plain(lines.stream().map(a -> a.local().amount()).reduce(BigDecimal.ZERO, BigDecimal::add)) : null, display(gbp));
  }

  private static boolean isDollar(Amount amount) {
    return amount.local().currency().equals(Currency.USD);
  }

  private BigDecimal gbp(Money amount) {
    return amount.in(closingFx).amount();
  }

  private BigDecimal dollarsOnly(Function<Local, BigDecimal> total) {
    return switch (calculation) {
      case Valuation v -> total.apply(new Local(Currency.USD, v.ledger(), v.openingUsd(), v.closingUsd(), BigDecimal.ZERO,
          BigDecimal.ZERO, List.of(), true));
      case CurrencyValuation c -> c.currencies().stream().filter(l -> l.currency().equals(Currency.USD)).map(total)
          .findFirst().orElse(BigDecimal.ZERO);
    };
  }

  /** To the last digit if everything is in dollars, and otherwise translated back from the total and rounded. */
  private String inDollars(Function<Local, BigDecimal> total, BigDecimal gbp, FxTable rates) {
    BigDecimal dollars = dollarsOnly(total);
    BigDecimal rate = rates.toBase(Currency.USD);
    return dollars.multiply(rate).compareTo(gbp) == 0 ? plain(dollars) : display(Decimals.divide(gbp, rate));
  }

  public List<Holding> holdings() {
    BigDecimal limit = result.policy().maxWeight();
    Set<String> over = Concentration.breaches(calculation, limit).stream()
        .map(f -> ((Finding.Weight) f).instrumentId()).collect(Collectors.toSet());
    return calculation.translatedHoldings().stream().map(h -> {
      Money price = new Money(instrument(h.instrumentId()).orElseThrow().closingPrice(), h.value().currency());
      return new Holding(h.instrumentId(), reference(h.instrumentId(), "symbol"), plain(h.units()), inDollars(price),
          inDollars(h.value()), display(h.baseValue()), percent(Concentration.weight(h, calculation)),
          display(h.baseContribution()), over.contains(h.instrumentId()), price.currency().code(), plain(price.amount()),
          plain(h.value().amount()));
    }).toList();
  }

  private String inDollars(Money amount) {
    return amount.currency().equals(Currency.USD) ? plain(amount.amount())
        : display(Decimals.divide(gbp(amount), closingFx.toBase(Currency.USD)));
  }

  public Cash cash() {
    Map<Currency, BigDecimal> expected = calculation.cash();
    Set<Currency> currencies = new TreeSet<>(Currency.ORDER);
    currencies.addAll(expected.keySet());
    rows(Role.CONTROL_CASH, closing).forEach(r -> currencies.add(new Currency(r.values().get("currency"))));
    List<CashBalance> balances = currencies.stream().map(c -> {
      Predicate<Map<String, String>> same = v -> v.get("currency").equals(c.code());
      Stated reported = stated(Role.CONTROL_CASH, closing, same, "amount");
      BigDecimal ours = expected.get(c);
      return new CashBalance(c.code(), stated(Role.OPENING_CASH, opening, same, "amount"), ours == null ? null : plain(ours),
          reported, ours == null || reported.amount() == null ? null
          : plain(ours.subtract(new BigDecimal(reported.amount()))));
    }).toList();
    CashBalance first = balances.getFirst();
    BigDecimal ours = first.expected() == null ? BigDecimal.ZERO : new BigDecimal(first.expected());
    String theirs = first.reported().amount();
    return new Cash(first.opening(), plain(ours), first.reported(),
        plain(theirs == null ? ours : ours.subtract(new BigDecimal(theirs))), first.currency(), balances);
  }

  /** Every event that moved cash, in the order applied, each with the balance of its currency. */
  public List<CashStep> cashSteps() {
    Map<Currency, BigDecimal> balances = new HashMap<>(result.book().openingCash());
    List<CashStep> steps = new ArrayList<>();
    for (Event event : result.book().events()) {
      String type;
      String instrument = null;
      String calculation;
      BigDecimal effect;
      switch (event) {
        case Event.Flow f -> {
          type = "FLOW";
          effect = f.amount();
          calculation = plain(f.amount());
        }
        case Event.Income i -> {
          type = "INCOME";
          instrument = i.instrumentId();
          effect = i.amount();
          calculation = plain(i.amount());
        }
        case Event.CashEntry e -> {
          type = e.kind().name();
          instrument = e.instrumentId();
          effect = e.amount();
          calculation = plain(e.amount());
        }
        case Event.Trade t -> {
          type = "TRADE";
          instrument = t.instrumentId();
          effect = t.units().multiply(t.price()).add(t.fee()).negate();
          calculation = "−(" + plain(t.units()) + " × " + plain(t.price()) + ") − " + plain(t.fee());
        }
        case Event.Exchange x -> {
          // A trade or dividend that the broker paid in another currency is a conversion too.
          type = row(x).values().get("type").equals("CONVERSION") ? "CONVERSION" : "SETTLEMENT";
          effect = x.amount().subtract(x.fee());
          calculation = plain(x.amount()) + (x.fee().signum() == 0 ? "" : " − " + plain(x.fee()));
        }
      }
      BigDecimal balance = balances.merge(event.currency(), effect, BigDecimal::add);
      steps.add(new CashStep(event.id(), row(event).values().get("occurred_at"), type, instrument, calculation,
          plain(effect), plain(balance), source(event), event.currency().code()));
    }
    return steps;
  }

  /** Empty if neither the book nor the statement knows the instrument. */
  public Optional<InstrumentTrace> instrumentTrace(String id) {
    Predicate<Map<String, String>> same = v -> v.get("instrument_id").equals(id);
    Stated reported = stated(Role.CONTROL_POSITIONS, closing, same, "units");
    Optional<Instrument> held = instrument(id);
    if (held.isEmpty() && reported.source() == null) {
      return Optional.empty();
    }
    List<UnitStep> steps = new ArrayList<>();
    BigDecimal units = held.map(Instrument::openingUnits).orElse(BigDecimal.ZERO);
    for (Event event : result.book().events()) {
      String at = row(event).values().get("occurred_at");
      if (event instanceof Event.Trade t && t.instrumentId().equals(id)) {
        units = units.add(t.units());
        steps.add(new UnitStep(t.id(), at, "TRADE", plain(t.units()), plain(t.price()), plain(t.fee()), null,
            plain(units), source(t)));
      } else if (event instanceof Event.Income i && i.instrumentId().equals(id)) {
        steps.add(new UnitStep(i.id(), at, "INCOME", null, null, null, plain(i.amount()), plain(units), source(i)));
      } else if (event instanceof Event.CashEntry e && id.equals(e.instrumentId())) {
        steps.add(new UnitStep(e.id(), at, e.kind().name(), null, null, null, plain(e.amount()), plain(units), source(e)));
      }
    }
    BigDecimal expected = calculation.units().get(id);
    String difference = expected == null || reported.amount() == null ? null
        : plain(expected.subtract(new BigDecimal(reported.amount())));
    Optional<atlas.domain.Holding> value = calculation.translatedHoldings().stream().filter(h -> h.instrumentId().equals(id)).findFirst();
    return Optional.of(new InstrumentTrace(id, reference(id, "symbol"), reference(id, "venue"),
        stated(Role.OPENING_POSITIONS, opening, same, "units"), quote(opening, id), quote(closing, id), rates(), steps,
        expected == null ? null : plain(expected), reported, difference,
        value.map(h -> inDollars(h.value())).orElse(null),
        value.map(h -> display(h.baseValue())).orElse(null),
        value.map(h -> percent(Concentration.weight(h, calculation))).orElse(null),
        value.map(h -> inDollars(h.contribution())).orElse(null),
        value.map(h -> display(h.baseContribution())).orElse(null),
        value.map(h -> plain(h.value().amount())).orElse(null),
        held.map(i -> i.currency().code()).orElse(null)));
  }

  public Risk risk() {
    BigDecimal limit = result.policy().maxWeight();
    List<Breach> breaches = Concentration.breaches(calculation, limit).stream().map(f -> {
      Finding.Weight w = (Finding.Weight) f;
      BigDecimal excess = w.actual().subtract(limit);
      // Significant digits, not places: a tiny excess must never read as zero.
      return new Breach(w.instrumentId(), plain(w.actual()), plain(excess),
          plain(excess.movePointRight(4).round(new MathContext(4, RoundingMode.HALF_EVEN))));
    }).toList();
    StressResult s = result.closingBook().stress(result.policy().shocks());
    return new Risk(plain(limit), breaches, plain(result.policy().shocks().equity()),
        plain(result.policy().shocks().usdInGbp()), display(s.baselineGbp()), display(s.equityEffectGbp()),
        display(s.currencyEffectGbp()), display(s.stressedGbp()), display(s.changeGbp()));
  }

  private Optional<Instrument> instrument(String id) {
    return Optional.ofNullable(instruments.get(id));
  }

  private @Nullable String reference(String id, String column) {
    String on = closing.toString(); // Dates in this format sort as text.
    return rowsOf(Role.INSTRUMENTS, closing, id).stream().map(BatchRow::values)
        .filter(v -> v.get("valid_from").compareTo(on) <= 0
            && (v.get("valid_to").isEmpty() || v.get("valid_to").compareTo(on) >= 0))
        .map(v -> v.get(column)).findFirst().orElse(null);
  }

  private Stated stated(Role role, LocalDate session, Predicate<Map<String, String>> which, String column) {
    BatchResult batch = batch(role, session);
    Optional<BatchRow> row = batch.rows().stream().filter(r -> which.test(r.values())).findFirst();
    return new Stated(row.map(r -> r.values().get(column)).orElse(null),
        row.map(r -> source(role, session, r)).orElse(null), batch.manifest().file(),
        batch.manifest().producingSystem());
  }

  private @Nullable Quote quote(LocalDate session, String id) {
    return instrumentRow(Role.PRICES, session, id).map(s -> {
      Map<String, String> v = rows(Role.PRICES, session).get(s.row() - 1).values();
      QuotationUnit unit = QuotationUnit.named(v.get("currency"));
      return new Quote(v.get("raw_close"), v.get("observed_at"), v.get("available_at"), v.get("source_id"), s, unit.code(),
          plain(new atlas.domain.Quote(new BigDecimal(v.get("raw_close")), unit).toPrice().amount()), unit.currency().code());
    }).orElse(null);
  }

  private List<Rate> rates() {
    List<Rate> rates = new ArrayList<>();
    for (LocalDate session : List.of(opening, closing)) {
      for (BatchRow row : rows(Role.FX, session)) {
        Map<String, String> v = row.values();
        rates.add(new Rate(session, v.get("quote_ccy"), v.get("rate"), v.get("observed_at"), v.get("available_at"),
            v.get("source_id"), source(Role.FX, session, row)));
      }
    }
    return rates;
  }

  private BatchRow row(Event event) {
    return rowsOf(Role.ACTIVITY, closing, event.id()).getFirst();
  }

  private Source source(Event event) {
    return source(Role.ACTIVITY, closing, row(event));
  }

  private Source source(Role role, LocalDate session, BatchRow row) {
    return new Source(batch(role, session).manifest().file(), row.number(), row.line());
  }

  private Optional<Source> instrumentRow(Role role, LocalDate session, String id) {
    return rowsOf(role, session, id).stream().findFirst()
        .map(r -> source(role, session, r));
  }

  private static List<Source> sources(List<Optional<Source>> found) {
    return found.stream().flatMap(Optional::stream).toList();
  }

  /** The rows of one instrument, or of one event, in file order. */
  private List<BatchRow> rowsOf(Role role, LocalDate session, String id) {
    BatchResult batch = batch(role, session);
    String column = role == Role.ACTIVITY ? "event_id" : "instrument_id";
    return indexes.computeIfAbsent(batch.manifest(), m -> batch.rows().stream()
        .collect(Collectors.groupingBy(r -> r.values().get(column)))).getOrDefault(id, List.of());
  }

  private List<BatchRow> rows(Role role, LocalDate session) {
    return batch(role, session).rows();
  }

  private BatchResult batch(Role role, LocalDate session) {
    return set.batches().stream()
        .filter(b -> b.manifest().role() == role && b.manifest().session().equals(session))
        .findFirst().orElseThrow();
  }

  private static String plain(BigDecimal value) {
    return value.toPlainString();
  }

  private static String percent(BigDecimal fraction) {
    return display(fraction.movePointRight(2));
  }

  private static String rate(BigDecimal value) {
    return value.setScale(8, RoundingMode.HALF_EVEN).toPlainString();
  }
}
