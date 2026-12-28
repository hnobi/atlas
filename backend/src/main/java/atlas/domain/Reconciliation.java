package atlas.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The two separate data checks: against the control statement, and of the P&L explanation. */
public final class Reconciliation {
  private static final BigDecimal TOLERANCE_GBP = new BigDecimal("0.01");

  private Reconciliation() {}

  /** Compares cash and the union of instruments exactly. There is no tolerance. */
  public static List<Finding> reconcile(Ledger expected, Control control) {
    List<Finding> breaks = new ArrayList<>();
    if (expected.cash().compareTo(control.cash()) != 0) {
      breaks.add(new Finding.Cash(expected.cash(), control.cash()));
    }
    Set<String> ids = new LinkedHashSet<>(expected.units().keySet());
    ids.addAll(control.units().keySet());
    for (String id : ids) {
      BigDecimal ours = expected.units().get(id);
      BigDecimal theirs = control.units().get(id);
      // compareTo, because equals treats 110 and 110.0 as different.
      if (ours == null || theirs == null || ours.compareTo(theirs) != 0) {
        breaks.add(new Finding.Units(id, ours, theirs));
      }
    }
    return List.copyOf(breaks);
  }

  /** Reports profit the effects do not explain, if it exceeds one penny either way. */
  public static Optional<Finding> unexplained(Attribution attribution) {
    BigDecimal residual = attribution.residual();
    return residual.abs().compareTo(TOLERANCE_GBP) > 0
        ? Optional.of(new Finding.Residual(residual))
        : Optional.empty();
  }
}
