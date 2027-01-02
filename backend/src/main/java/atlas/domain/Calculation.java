package atlas.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** A valued book, whichever method valued it. */
public sealed interface Calculation permits Valuation, CurrencyValuation {
  BaseFigures figures();

  /** The expected cash of each balance, dollars first. A currency without a balance is not in it. */
  Map<Currency, BigDecimal> cash();

  /** In the order of the report. */
  Map<String, BigDecimal> units();

  /** In the order of the report. */
  List<Holding> translatedHoldings();

  /** Book value in the base currency after both shocks. */
  BigDecimal stressed(Shocks shocks);
}
