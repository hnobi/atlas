package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * A book in several currencies. Everything is added up within a currency and translated once, at the end. This is the
 * calculation of method 3. Valuation is that of methods 1 and 2, which never changes again. For a book in dollars
 * both give the same. See docs/spec/03-methodology.md.
 */
public record CurrencyValuation(List<Local> currencies, FxRates openingFx, FxRates closingFx) {

  /** One currency before any exchange rate. */
  public record Local(Currency currency, Ledger ledger, BigDecimal opening, BigDecimal closing, BigDecimal market,
      BigDecimal execution) {}

  /** What a change of the exchange rate did to the value that was there at the opening. */
  public record Effect(Money opening, Money effect) {}

  public CurrencyValuation {
    currencies = List.copyOf(currencies);
    require(openingFx.base().equals(closingFx.base()), "The base currency cannot change between two closes");
  }

  public static CurrencyValuation calculate(List<CurrencyBook> books, FxRates openingFx, FxRates closingFx) {
    Set<Currency> currencies = new HashSet<>();
    Set<String> instruments = new HashSet<>();
    List<Local> locals = new ArrayList<>();
    for (CurrencyBook book : books) {
      require(currencies.add(book.currency()), "Two parts of this book are in " + book.currency());
      book.instruments().forEach(i -> require(instruments.add(i.id()), "Duplicate instrument: " + i.id()));
      locals.add(local(book));
    }
    CurrencyValuation valuation = new CurrencyValuation(locals, openingFx, closingFx);
    BaseFigures figures = valuation.figures();
    require(figures.opening().signum() > 0 && figures.closing().signum() > 0,
        "Book value must be positive at both closes");
    return valuation;
  }

  private static Local local(CurrencyBook book) {
    Map<String, Instrument> instruments = new LinkedHashMap<>();
    Map<String, BigDecimal> units = new LinkedHashMap<>();
    BigDecimal opening = book.openingCash();
    BigDecimal market = BigDecimal.ZERO;
    for (Instrument i : book.instruments()) {
      instruments.put(i.id(), i);
      units.put(i.id(), i.openingUnits());
      opening = opening.add(i.openingUnits().multiply(i.openingPrice()));
      market = market.add(i.openingUnits().multiply(i.closingPrice().subtract(i.openingPrice())));
    }
    // First, because it refuses an event for an instrument that the book does not have.
    Ledger ledger = Journal.replay(book.openingCash(), units, book.events());
    BigDecimal execution = BigDecimal.ZERO;
    for (Event event : book.events()) {
      if (event instanceof Event.Trade t) {
        execution = execution.add(
            t.units().multiply(instruments.get(t.instrumentId()).closingPrice().subtract(t.price())));
      }
    }
    BigDecimal closing = ledger.cash();
    for (Map.Entry<String, BigDecimal> held : ledger.units().entrySet()) {
      closing = closing.add(held.getValue().multiply(instruments.get(held.getKey()).closingPrice()));
    }
    return new Local(book.currency(), ledger, opening, closing, market, execution);
  }

  public BaseFigures figures() {
    BigDecimal opening = sum(Local::opening, openingFx);
    BigDecimal closing = sum(Local::closing, closingFx);
    BigDecimal flow = sum(l -> l.ledger().netFlow(), closingFx);
    BigDecimal currency = effects().stream().map(e -> e.effect().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
    // The result comes from the totals and each effect from its own amounts, so the residual compares the two.
    return new BaseFigures(closingFx.base(), opening, closing, flow, new Attribution(
        closing.subtract(opening).subtract(flow), sum(Local::market, closingFx), sum(Local::execution, closingFx),
        sum(l -> l.ledger().income(), closingFx), sum(l -> l.ledger().fees().negate(), closingFx),
        sum(l -> l.ledger().interest(), closingFx), sum(l -> l.ledger().taxes(), closingFx), currency));
  }

  /** One for each currency that had a value at the opening, apart from the base currency, which has no rate. */
  public List<Effect> effects() {
    return currencies.stream().filter(l -> l.opening().signum() != 0 && !l.currency().equals(closingFx.base()))
        .map(l -> {
          Money opening = new Money(l.opening(), l.currency());
          return new Effect(opening, new Money(
              opening.in(closingFx).amount().subtract(opening.in(openingFx).amount()), closingFx.base()));
        }).toList();
  }

  private BigDecimal sum(Function<Local, BigDecimal> amount, FxTable rates) {
    return currencies.stream().map(l -> new Money(amount.apply(l), l.currency()).in(rates))
        .reduce(new Money(BigDecimal.ZERO, rates.base()), Money::plus).amount();
  }
}
