package atlas.domain;

import java.math.BigDecimal;
import java.util.List;

/** A valued book, whichever method valued it. */
public sealed interface Calculation permits Valuation, CurrencyValuation {
  BaseFigures figures();

  Ledger ledger();

  /** In the order of the report. */
  List<Holding> translatedHoldings();

  /** Book value in the base currency after both shocks. */
  BigDecimal stressed(Shocks shocks);
}
