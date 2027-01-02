package atlas.domain;

import atlas.domain.Finding.Valuation.Measure;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** The separate data checks: control statement, P&L explanation and external valuation. */
public final class Reconciliation {
  private Reconciliation() {}

  /**
   * Compares each cash balance and the union of instruments exactly. There is no tolerance, and no balance makes up for
   * another. A balance of ours needs a row even at zero. A stated zero in a currency without a balance is no difference.
   */
  public static List<Finding> reconcile(Map<Currency, BigDecimal> cash, Map<String, BigDecimal> units, Control control) {
    List<Finding> breaks = new ArrayList<>();
    Set<Currency> currencies = new LinkedHashSet<>(cash.keySet());
    currencies.addAll(control.cash().keySet());
    for (Currency currency : currencies) {
      BigDecimal ours = cash.get(currency);
      BigDecimal theirs = control.cash().get(currency);
      if (theirs == null || (ours == null ? BigDecimal.ZERO : ours).compareTo(theirs) != 0) {
        breaks.add(new Finding.Cash(currency, ours, theirs));
      }
    }
    Set<String> ids = new LinkedHashSet<>(units.keySet());
    ids.addAll(control.units().keySet());
    for (String id : ids) {
      BigDecimal ours = units.get(id);
      BigDecimal theirs = control.units().get(id);
      // compareTo, because equals treats 110 and 110.0 as different.
      if (ours == null || theirs == null || ours.compareTo(theirs) != 0) {
        breaks.add(new Finding.Units(id, ours, theirs));
      }
    }
    return List.copyOf(breaks);
  }

  /**
   * Compares both sides at reporting precision, as the contract asks, and reports gaps above the smallest unit of the
   * currency, such as one penny. The flow is compared too, because a different flow would mean the two profits measure
   * different things.
   */
  public static List<Finding> compare(BaseFigures ours, ExternalValuation theirs) {
    BigDecimal tolerance = ours.currency().minorUnit();
    return Stream.of(
            valuation(Measure.BOOK_VALUE, ours.closing(), theirs.bookValue()),
            valuation(Measure.NET_FLOW, ours.flow(), theirs.netFlow()),
            valuation(Measure.PNL, ours.attribution().economicPnl(), theirs.pnl()))
        .filter(f -> f.differenceGbp().abs().compareTo(tolerance) > 0)
        .map(Finding.class::cast)
        .toList();
  }

  private static Finding.Valuation valuation(Measure measure, BigDecimal ours, BigDecimal theirs) {
    return new Finding.Valuation(measure, Decimals.reported(ours), Decimals.reported(theirs));
  }

  /** Reports profit the effects do not explain, if it exceeds the smallest unit of the currency either way. */
  public static Optional<Finding> unexplained(BaseFigures figures) {
    BigDecimal residual = figures.attribution().residual();
    return residual.abs().compareTo(figures.currency().minorUnit()) > 0
        ? Optional.of(new Finding.Residual(residual))
        : Optional.empty();
  }
}
