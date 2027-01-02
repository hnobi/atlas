package atlas.domain;

import java.util.ArrayList;
import java.util.List;

/** Runs one close: value the expected book, check it, then assess risk. */
public final class Close {
  private Close() {}

  /** Pass null for the external valuation if there is none. The result is then marked UNVERIFIED. */
  public static CloseResult run(Book book, Control control, Policy policy, ExternalValuation external) {
    return run(book, control, policy, external, Valuation.calculate(book));
  }

  /** The same for a book that is valued already. */
  public static CloseResult run(Book book, Control control, Policy policy, ExternalValuation external,
      Calculation calculation) {
    BaseFigures figures = calculation.figures();

    List<Finding> findings = new ArrayList<>(Reconciliation.reconcile(calculation.cash(), calculation.units(), control));

    Reconciliation.unexplained(figures).ifPresent(findings::add);

    if (external != null) {
      findings.addAll(Reconciliation.compare(figures, external));
    }
    // Always assessed: a data problem must not hide a breach.
    findings.addAll(Concentration.breaches(calculation, policy.maxWeight()));
    return new CloseResult(book, policy, calculation, external, false, findings,
        calculation.stressed(policy.shocks()));
  }
}
