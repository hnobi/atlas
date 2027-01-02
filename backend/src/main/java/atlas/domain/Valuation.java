package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The expected book valued at both closes. All figures are unrounded. FX is GBP per USD. */
public record Valuation(
    Ledger ledger,
    List<HoldingValue> holdings,
    BigDecimal openingUsd,
    BigDecimal closingUsd,
    BigDecimal openingFx,
    BigDecimal closingFx,
    Attribution attribution) implements Calculation {
  public Valuation {
    holdings = List.copyOf(holdings);
  }

  @Override
  public BaseFigures figures() {
    return new BaseFigures(Currency.GBP, openingGbp(), closingGbp(), flowGbp(), attribution);
  }

  @Override
  public Map<Currency, BigDecimal> cash() {
    return Map.of(Currency.USD, ledger.cash());
  }

  @Override
  public Map<String, BigDecimal> units() {
    return ledger.units();
  }

  @Override
  public List<Holding> translatedHoldings() {
    return holdings.stream().map(h -> new Holding(h.instrumentId(), h.units(), new Money(h.valueUsd(), Currency.USD),
        new Money(h.localPnlUsd(), Currency.USD), h.valueUsd().multiply(closingFx), h.localPnlUsd().multiply(closingFx)))
        .toList();
  }

  @Override
  public BigDecimal stressed(Shocks shocks) {
    return Stress.apply(this, shocks);
  }

  public BigDecimal openingGbp() {
    return openingUsd.multiply(openingFx);
  }

  public BigDecimal closingGbp() {
    return closingUsd.multiply(closingFx);
  }

  public BigDecimal flowGbp() {
    return ledger.netFlow().multiply(closingFx);
  }

  /** Profit in USD: the change in value that contributions do not account for. */
  public BigDecimal localPnlUsd() {
    return closingUsd.subtract(openingUsd).subtract(ledger.netFlow());
  }

  public static Valuation calculate(Book book) {
    Map<String, BigDecimal> openingUnits = new LinkedHashMap<>();
    Map<String, BigDecimal> closingPrices = new HashMap<>();
    Map<String, BigDecimal> local = new HashMap<>();
    require(book.openingCash().keySet().equals(Set.of(Currency.USD)), "This method knows one cash balance, in dollars");
    BigDecimal openingCash = book.openingCash().get(Currency.USD);
    BigDecimal openingUsd = openingCash;
    BigDecimal market = BigDecimal.ZERO;
    for (Instrument i : book.instruments()) {
      require(i.currency().equals(Currency.USD), "This method values dollars only: " + i.id());
      openingUnits.put(i.id(), i.openingUnits());
      closingPrices.put(i.id(), i.closingPrice());
      openingUsd = openingUsd.add(i.openingUnits().multiply(i.openingPrice()));
      BigDecimal move = i.openingUnits().multiply(i.closingPrice().subtract(i.openingPrice()));
      market = market.add(move);
      local.put(i.id(), move);
    }

    // Replay first: it rejects unknown instruments, so the lookups below cannot miss.
    Ledger ledger = Journal.replay(openingCash, openingUnits, book.events());

    BigDecimal execution = BigDecimal.ZERO;
    for (Event event : book.events()) {
      require(event.currency().equals(Currency.USD), "This method knows dollars only: " + event.id());
      switch (event) {
        case Event.Flow f -> { } // A contribution, not a result.
        case Event.Exchange x -> throw new InvalidInputException("This method knows no conversions: " + x.id());
        case Event.Trade t -> {
          BigDecimal versusClose =
              t.units().multiply(closingPrices.get(t.instrumentId()).subtract(t.price()));
          execution = execution.add(versusClose);
          local.merge(t.instrumentId(), versusClose.subtract(t.fee()), BigDecimal::add);
        }
        case Event.Income i -> local.merge(i.instrumentId(), i.amount(), BigDecimal::add);
        case Event.CashEntry e -> {
          if (e.instrumentId() != null) {
            local.merge(e.instrumentId(), e.amount(), BigDecimal::add);
          }
        }
      }
    }

    List<HoldingValue> holdings = new ArrayList<>();
    BigDecimal closingUsd = ledger.cash();
    for (Map.Entry<String, BigDecimal> held : ledger.units().entrySet()) {
      BigDecimal value = held.getValue().multiply(closingPrices.get(held.getKey()));
      closingUsd = closingUsd.add(value);
      holdings.add(new HoldingValue(held.getKey(), held.getValue(), value, local.get(held.getKey())));
    }
    require(openingUsd.signum() > 0 && closingUsd.signum() > 0, "Book value must be positive at both closes");

    BigDecimal x0 = book.openingFx().gbpPerUsd();
    BigDecimal x1 = book.closingFx().gbpPerUsd();
    // Profit comes from the two totals, the effects from their own drivers. The residual compares them.
    BigDecimal pnl = closingUsd.multiply(x1)
        .subtract(openingUsd.multiply(x0))
        .subtract(ledger.netFlow().multiply(x1));
    Attribution attribution = new Attribution(
        pnl,
        market.multiply(x1),
        execution.multiply(x1),
        ledger.income().multiply(x1),
        ledger.fees().negate().multiply(x1),
        ledger.interest().multiply(x1),
        ledger.taxes().multiply(x1),
        openingUsd.multiply(x1.subtract(x0)),
        BigDecimal.ZERO);
    return new Valuation(ledger, holdings, openingUsd, closingUsd, x0, x1, attribution);
  }
}
