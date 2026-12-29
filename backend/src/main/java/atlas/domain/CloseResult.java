package atlas.domain;

import java.math.BigDecimal;
import java.util.List;

/** The complete result of one run. The statuses are derived from the findings, so they cannot disagree. */
public record CloseResult(
    Book book,
    Policy policy,
    Valuation valuation,
    ExternalValuation external,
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

  public ExternalStatus externalStatus() {
    if (external == null) {
      return ExternalStatus.UNVERIFIED;
    }
    return findings.stream().anyMatch(Finding.Valuation.class::isInstance)
        ? ExternalStatus.BREAK
        : ExternalStatus.VERIFIED;
  }

  public BigDecimal scenarioChangeGbp() {
    return stressedGbp.subtract(valuation.closingGbp());
  }
}
