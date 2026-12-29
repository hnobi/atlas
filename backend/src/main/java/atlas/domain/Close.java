package atlas.domain;

import java.util.ArrayList;
import java.util.List;

/** Runs one close: value the expected book, check it, then assess risk. */
public final class Close {
  private Close() {}

  /** Pass null for the external valuation if there is none. The result is then marked UNVERIFIED. */
  public static CloseResult run(Book book, Control control, Policy policy, ExternalValuation external) {
    Valuation valuation = Valuation.calculate(book);

    List<Finding> findings = new ArrayList<>(Reconciliation.reconcile(valuation.ledger(), control));

    Reconciliation.unexplained(valuation.attribution()).ifPresent(findings::add);
    
    if (external != null) {
      findings.addAll(Reconciliation.compare(valuation, external));
    }
    // Always assessed: a data problem must not hide a breach.
    findings.addAll(Concentration.breaches(valuation, policy.maxWeight()));
    return new CloseResult(book, policy, valuation, external, false, findings, Stress.apply(valuation, policy.shocks()));
  }
}
