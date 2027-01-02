package atlas.domain;

import atlas.domain.Finding.Opening.Item;
import atlas.domain.Finding.PreviousClose.Reason;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Checks that a session opens exactly where the previous verified session closed. */
public final class OpeningCheck {
  private OpeningCheck() {}

  /**
   * Returns today's result with the outcome added. Pass null if the previous session produced no result.
   * An unverified previous close blocks today, so one bad session holds up every later one until it is fixed.
   */
  public static CloseResult link(CloseResult today, ClosingBook previous) {
    List<Finding> findings = new ArrayList<>();
    if (previous == null || !previous.verified()) {
      findings.add(new Finding.PreviousClose(Reason.NOT_VERIFIED));
    } else if (!previous.session().equals(today.book().start())) {
      findings.add(new Finding.PreviousClose(Reason.SESSION_GAP));
    } else {
      compare(previous, today.book(), findings);
    }
    findings.addAll(today.findings());
    return new CloseResult(today.book(), today.policy(), today.calculation(), today.external(), true,
        findings, today.stressedGbp());
  }

  private static void compare(ClosingBook closed, Book today, List<Finding> findings) {
    // As for units, a balance that one side does not have is zero.
    Set<Currency> balances = new LinkedHashSet<>(closed.cash().keySet());
    balances.addAll(today.openingCash().keySet());
    for (Currency currency : balances) {
      BigDecimal before = closed.cash().getOrDefault(currency, BigDecimal.ZERO);
      BigDecimal now = today.openingCash().getOrDefault(currency, BigDecimal.ZERO);
      if (before.compareTo(now) != 0) {
        findings.add(new Finding.Opening(Item.CASH, null, currency, before, now));
      }
    }

    Map<String, BigDecimal> openingUnits = new HashMap<>();
    today.instruments().forEach(i -> openingUnits.put(i.id(), i.openingUnits()));
    Set<String> ids = new LinkedHashSet<>(closed.units().keySet());
    today.instruments().forEach(i -> ids.add(i.id()));
    for (String id : ids) {
      // Both books state complete coverage, so an absent instrument is held at zero.
      addIfDifferent(findings, Item.UNITS, id, closed.units().getOrDefault(id, BigDecimal.ZERO),
          openingUnits.getOrDefault(id, BigDecimal.ZERO));
    }

    // Marks matter as much as units: revising one overnight moves value that neither report explains.
    for (Instrument i : today.instruments()) {
      if (i.openingUnits().signum() > 0 && closed.prices().containsKey(i.id())) {
        Currency before = closed.currencies().get(i.id());
        if (!before.equals(i.currency())) {
          findings.add(new Finding.OpeningCurrency(i.id(), before, i.currency()));
          continue;
        }
        addIfDifferent(findings, Item.PRICE, i.id(), closed.prices().get(i.id()), i.openingPrice());
      }
    }
    FxFix before = closed.fx();
    FxFix now = today.openingFx();
    addIfDifferent(findings, Item.USD_PER_EUR, null, before.usdPerEur(), now.usdPerEur());
    addIfDifferent(findings, Item.GBP_PER_EUR, null, before.gbpPerEur(), now.gbpPerEur());
  }

  private static void addIfDifferent(
      List<Finding> findings, Item item, String instrumentId, BigDecimal previous, BigDecimal opening) {
    if (previous.compareTo(opening) != 0) {
      findings.add(new Finding.Opening(item, instrumentId, previous, opening));
    }
  }
}
