package atlas.domain;

import java.math.BigDecimal;
import java.util.List;

/** A deterministic what-if. It says nothing about how likely the shock is. */
public final class Stress {
  private Stress() {}

  /** Book value in GBP after both shocks. Cash is exposed to the currency only. */
  public static BigDecimal apply(Valuation baseline, Shocks shocks) {
    BigDecimal cash = baseline.ledger().cash();
    BigDecimal equity = baseline.closingUsd().subtract(cash);
    return cash.add(equity.multiply(BigDecimal.ONE.add(shocks.equity())))
        .multiply(baseline.closingFx())
        .multiply(BigDecimal.ONE.add(shocks.usdInGbp()));
  }

  /** The closing book of one currency. */
  public record Part(Currency currency, BigDecimal cash, BigDecimal equity) {}

  /** For several currencies. Shares fall in each of them, and the shock to the dollar reaches only what is in dollars. */
  public static StressResult explain(List<Part> parts, FxTable rates, Shocks shocks) {
    return parts.stream().map(p -> {
      BigDecimal rate = new Money(BigDecimal.ONE, p.currency()).in(rates).amount();
      return explain(p.cash(), p.equity(), rate, p.currency().equals(Currency.USD) ? shocks
          : new Shocks(shocks.equity(), BigDecimal.ZERO));
    }).reduce(StressResult::plus).orElseThrow();
  }

  /** The same shock, split into its two effects. FX is GBP per USD. */
  public static StressResult explain(BigDecimal cash, BigDecimal equity, BigDecimal fx, Shocks shocks) {
    BigDecimal shocked = cash.add(equity.multiply(BigDecimal.ONE.add(shocks.equity())));
    return new StressResult(cash.add(equity).multiply(fx), equity.multiply(shocks.equity()).multiply(fx),
        shocked.multiply(fx).multiply(shocks.usdInGbp()));
  }
}
