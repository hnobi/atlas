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
import atlas.report.ValidationWriter;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** The contract in docs/01-product.md section 4 and docs/02-data.md section 8. Released, so it must not change. */
final class MethodOne implements Method {
  @Override
  public int number() {
    return 1;
  }

  @Override
  public Mandate policy(byte[] content) {
    return Mandate.read(content, Rules.ONE);
  }

  @Override
  public ValidationResult validate(SourceFile manifest, InputFiles files, boolean arriving) {
    return BatchValidator.validate(manifest, files, arriving, Rules.ONE);
  }

  @Override
  public CloseResult calculate(ValidationResult accepted) {
    CloseInput input = CloseAssembler.assemble(accepted);
    return Close.run(input.book(), input.control(), input.policy(), input.external());
  }

  @Override
  public ObjectNode report(BatchSession s) {
    if (s.result() != null) {
      return ReportWriter.batchReport(s.result(), s.manifest().sha256(), Build.version(), s.set());
    }
    return s.reason() != null
        ? ReportWriter.invalidReport(s.reason())
        : ValidationWriter.validationReport(s.set(), s.manifest().sha256(), Build.version(), false);
  }
}
