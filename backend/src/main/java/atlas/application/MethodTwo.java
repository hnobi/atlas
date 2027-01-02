package atlas.application;

import atlas.domain.CloseResult;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.BatchValidator.Rules;
import atlas.ingestion.Evidence;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Mandate;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.ReportWriter;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Method 1 with stricter rules for times and rates, entries for fees, taxes and interest, and the evidence behind each
 * check. See docs/spec/02-business-rules.md. Released, so it must not change.
 */
final class MethodTwo implements Method {
  private final Method one = new MethodOne();

  @Override
  public int number() {
    return 2;
  }

  @Override
  public Mandate policy(byte[] content) {
    return Mandate.read(content, Rules.TWO);
  }

  @Override
  public ValidationResult validate(SourceFile manifest, InputFiles files, boolean arriving) {
    return BatchValidator.validate(manifest, files, arriving, Rules.TWO);
  }

  @Override
  public CloseResult calculate(ValidationResult accepted) {
    return judge(accepted, one.calculate(accepted));
  }

  /** An external valuation made from the same prices or rates proves nothing. */
  static CloseResult judge(ValidationResult accepted, CloseResult result) {
    return Evidence.ofValuation(accepted.manifest()) == Evidence.SHARED_SOURCE ? result.withSharedValuation() : result;
  }

  @Override
  public ObjectNode report(BatchSession session) {
    ObjectNode report = one.report(session);
    if (session.result() != null) {
      ReportWriter.addCashEntries(report, session.result(), session.set().mandate().largeFlow());
      ReportWriter.addEvidence(report, Evidence.ofValuation(session.set().manifest()));
      ReportWriter.addBasis(report, session.set());
    }
    return report;
  }
}
