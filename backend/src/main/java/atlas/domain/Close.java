package atlas.domain;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Runs one close: value the expected book, check it, then assess risk. */
public final class Close {
  private Close() {}

  /** Pass null for the external valuation if there is none. The result is then marked UNVERIFIED. */
  public static CloseResult run(Book book, Control control, Policy policy, ExternalValuation external) {
    return run(book, control, policy, external, null);
  }

  /** The same with the calculation for several currencies, whose figures then count. Methods 1 and 2 have none. */
  public static CloseResult run(Book book, Control control, Policy policy, ExternalValuation external,
      @Nullable CurrencyValuation currencies) {
    Valuation valuation = Valuation.calculate(book);
    BaseFigures figures = currencies == null ? valuation.figures() : currencies.figures();

    List<Finding> findings = new ArrayList<>(Reconciliation.reconcile(valuation.ledger(), control));

    Reconciliation.unexplained(figures).ifPresent(findings::add);

    if (external != null) {
      findings.addAll(Reconciliation.compare(figures, external));
    }
    // Always assessed: a data problem must not hide a breach.
    findings.addAll(Concentration.breaches(valuation, policy.maxWeight()));
    return new CloseResult(book, policy, valuation, currencies, external, false, findings,
        Stress.apply(valuation, policy.shocks()));
  }
}
