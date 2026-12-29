package atlas.domain;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** The complete result of one run. The statuses are derived from the findings, so they cannot disagree. */
public record CloseResult(
    Book book,
    Policy policy,
    Valuation valuation,
    ExternalValuation external,
    boolean openingChecked,
    List<Finding> findings,
    BigDecimal stressedGbp) {
  public CloseResult {
    findings = List.copyOf(findings);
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
    return status(external != null, f -> f instanceof Finding.Valuation);
  }

  /** Whether the opening book is the previous verified close. */
  public CheckStatus openingStatus() {
    return status(openingChecked, f -> f instanceof Finding.Opening || f instanceof Finding.PreviousClose);
  }

  private CheckStatus status(boolean checked, Predicate<Finding> isBreak) {
    if (!checked) {
      return CheckStatus.UNVERIFIED;
    }
    return findings.stream().anyMatch(isBreak) ? CheckStatus.BREAK : CheckStatus.VERIFIED;
  }

  public ClosingBook closingBook() {
    Map<String, BigDecimal> prices = new HashMap<>();
    book.instruments().forEach(i -> prices.put(i.id(), i.closingPrice()));
    return new ClosingBook(book.end(), dataStatus() == DataStatus.READY_FOR_REVIEW, valuation.ledger().cash(),
        valuation.ledger().units(), prices, book.closingFx());
  }

  public BigDecimal scenarioChangeGbp() {
    return stressedGbp.subtract(valuation.closingGbp());
  }
}
