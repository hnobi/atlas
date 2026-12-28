package atlas.domain;

import java.util.ArrayList;
import java.util.List;

/** Runs one close: value the expected book, check it, then assess risk. */
public final class Close {
  private Close() {}

  public static CloseResult run(Book book, Control control, Policy policy) {
    Valuation valuation = Valuation.calculate(book);

    List<Finding> findings = new ArrayList<>(Reconciliation.reconcile(valuation.ledger(), control));

    Reconciliation.unexplained(valuation.attribution()).ifPresent(findings::add);
    
    // Always assessed: a data problem must not hide a breach.
    findings.addAll(Concentration.breaches(valuation, policy.maxWeight()));
    return new CloseResult(book, policy, valuation, findings, Stress.apply(valuation, policy.shocks()));
  }
}
