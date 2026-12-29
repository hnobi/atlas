package atlas.cli;

import atlas.domain.Close;
import atlas.domain.CloseResult;
import atlas.domain.DataStatus;
import atlas.domain.InvalidInputException;
import atlas.domain.OpeningCheck;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.CloseAssembler;
import atlas.ingestion.CloseInput;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintStream;
import java.nio.file.Path;

/**
 * One batch set taken as far as it will go. The result is null if the inputs were refused, and the set is
 * null if even the manifest was unusable. The reason explains a refusal that is not in the set's errors.
 */
record BatchSession(SourceFile manifest, ValidationResult set, CloseResult result, String reason) {

  static BatchSession run(String name, PrintStream err) {
    SourceFile manifest = null;
    ValidationResult set = null;
    try {
      manifest = Main.open(name, err);
      set = BatchValidator.validate(manifest, Path.of(name).toAbsolutePath().getParent());
      if (!set.accepted()) {
        return new BatchSession(manifest, set, null, null);
      }
      CloseInput input = CloseAssembler.assemble(set);
      CloseResult result = Close.run(input.book(), input.control(), input.policy(), input.external());
      return new BatchSession(manifest, set, result, null);
    } catch (InvalidInputException e) {
      return new BatchSession(manifest, set, null, e.getMessage());
    }
  }

  /** The same session with its opening book checked against the one before. */
  BatchSession after(BatchSession previous) {
    return result == null ? this : new BatchSession(manifest, set, OpeningCheck.link(result, previous.result), reason);
  }

  int exitCode() {
    if (result == null) {
      return Main.INVALID;
    }
    return result.dataStatus() == DataStatus.BLOCKED ? Main.BLOCKED : Main.READY;
  }

  ObjectNode report() {
    if (result != null) {
      return ReportWriter.batchReport(result, manifest.sha256(), Main.buildVersion(), set);
    }
    return reason != null
        ? ReportWriter.invalidReport(reason)
        : ValidationWriter.validationReport(set, manifest.sha256(), Main.buildVersion(), false);
  }
}
