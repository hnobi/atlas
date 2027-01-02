package atlas.application;

import atlas.domain.Close;
import atlas.domain.CloseResult;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.BatchValidator.Rules;
import atlas.ingestion.CloseAssembler;
import atlas.ingestion.CloseInput;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Mandate;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.ReportWriter;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Method 2 with an FX policy and a calculation for several currencies. Not released: other currencies, conversions
 * and exchange calendars still have to come, and the report may change until then. See docs/spec/18-fx-policy.md.
 */
final class MethodThree implements Method {
  private final Method two = new MethodTwo();

  @Override
  public int number() {
    return 3;
  }

  @Override
  public boolean needsFxPolicy() {
    return true;
  }

  @Override
  public Mandate policy(byte[] content) {
    return Mandate.read(content, Rules.THREE);
  }

  @Override
  public ValidationResult validate(SourceFile manifest, InputFiles files, boolean arriving) {
    return BatchValidator.validate(manifest, files, arriving, Rules.THREE);
  }

  @Override
  public CloseResult calculate(ValidationResult accepted) {
    CloseInput input = CloseAssembler.assemble(accepted);
    return MethodTwo.judge(accepted, Close.run(input.book(), input.control(), input.policy(), input.external(),
        CloseAssembler.currencies(accepted, input.book())));
  }

  @Override
  public ObjectNode report(BatchSession session) {
    ObjectNode report = two.report(session);
    if (session.result() != null) {
      ReportWriter.addCurrencies(report, session.result(), session.set());
    }
    return report;
  }
}
