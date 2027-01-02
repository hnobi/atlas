package atlas.domain;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/** The complete result of one run. The statuses are derived from the findings, so they cannot disagree. */
public record CloseResult(
    Book book,
    Policy policy,
    Calculation calculation,
    ExternalValuation external,
    boolean openingChecked,
    List<Finding> findings,
    BigDecimal stressedGbp) {
  public CloseResult {
    findings = List.copyOf(findings);
  }

  /** The same result with the external valuation known to share a source with the prices or rates. */
  public CloseResult withSharedValuation() {
    ExternalValuation shared =
        new ExternalValuation(external.bookValue(), external.netFlow(), external.pnl(), true);
    return new CloseResult(book, policy, calculation, shared, openingChecked, findings, stressedGbp);
  }

  /** What the run reports in the base currency. */
  public BaseFigures figures() {
    return calculation.figures();
  }

  /** Null for methods 1 and 2, which know dollars only. */
  public @Nullable CurrencyValuation currencies() {
    return calculation instanceof CurrencyValuation c ? c : null;
  }

  public DataStatus dataStatus() {
    return findings.stream().anyMatch(Finding::blocks) ? DataStatus.BLOCKED : DataStatus.READY_FOR_REVIEW;
  }

  public RiskStatus riskStatus() {
    if (dataStatus() == DataStatus.BLOCKED) {
      return RiskStatus.PROVISIONAL;
    }
    return findings.isEmpty() ? RiskStatus.CLEAR : RiskStatus.BREACH;
  }

  public CheckStatus externalStatus() {
    CheckStatus status = status(external != null, f -> f instanceof Finding.Valuation);
    return status == CheckStatus.VERIFIED && external.sharesASource() ? CheckStatus.UNVERIFIED : status;
  }

  /** Whether the opening book is the previous verified close. */
  public CheckStatus openingStatus() {
    return status(openingChecked, f -> f instanceof Finding.Opening
        || f instanceof Finding.OpeningCurrency || f instanceof Finding.PreviousClose);
  }

  private CheckStatus status(boolean checked, Predicate<Finding> isBreak) {
    if (!checked) {
      return CheckStatus.UNVERIFIED;
    }
    return findings.stream().anyMatch(isBreak) ? CheckStatus.BREAK : CheckStatus.VERIFIED;
  }

  public ClosingBook closingBook() {
    Map<String, BigDecimal> prices = new HashMap<>();
    Map<String, Currency> currencies = new HashMap<>();
    book.instruments().forEach(i -> {
      prices.put(i.id(), i.closingPrice());
      currencies.put(i.id(), i.currency());
    });
    return new ClosingBook(book.end(), dataStatus() == DataStatus.READY_FOR_REVIEW,
        calculation.ledger().cash(), calculation.ledger().units(), prices, currencies, book.closingFx());
  }

  public BigDecimal scenarioChangeGbp() {
    return stressedGbp.subtract(figures().closing());
  }
}
