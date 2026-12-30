package atlas.application;

import atlas.domain.Close;
import atlas.domain.CloseResult;
import atlas.domain.ClosingBook;
import atlas.domain.InvalidInputException;
import atlas.domain.OpeningCheck;
import atlas.ingestion.BatchValidator;
import atlas.ingestion.CloseAssembler;
import atlas.ingestion.CloseInput;
import atlas.ingestion.InputFiles;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import atlas.report.ReportWriter;
import atlas.report.ValidationWriter;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * One batch set taken as far as it will go. The result is null if the inputs were refused, and the set is
 * null if even the manifest was unusable. The reason explains a refusal that is not in the set's errors.
 */
public record BatchSession(SourceFile manifest, ValidationResult set, CloseResult result, String reason) {

  public static BatchSession run(Path path, Consumer<String> digests) {
    SourceFile manifest;
    try {
      manifest = SourceFile.read(path);
    } catch (InvalidInputException e) {
      return new BatchSession(null, null, null, e.getMessage());
    }
    digests.accept(manifest.sha256());
    return of(manifest, InputFiles.in(path.toAbsolutePath().getParent()), BatchValidator::validate);
  }

  static BatchSession stored(SourceFile manifest, InputFiles files) {
    return of(manifest, files, BatchValidator::validateStored);
  }

  private static BatchSession of(SourceFile manifest, InputFiles files,
      BiFunction<SourceFile, InputFiles, ValidationResult> check) {
    ValidationResult set = null;
    try {
      set = check.apply(manifest, files);
      return new BatchSession(manifest, set, set.accepted() ? calculate(CloseAssembler.assemble(set)) : null, null);
    } catch (InvalidInputException e) {
      return new BatchSession(manifest, set, null, e.getMessage());
    }
  }

  private static CloseResult calculate(CloseInput input) {
    return Close.run(input.book(), input.control(), input.policy(), input.external());
  }

  /** The same session with its opening book checked against the one before. */
  BatchSession after(BatchSession previous) {
    return openedFrom(previous.result == null ? null : previous.result.closingBook());
  }

  /** Pass null if the previous session produced no figures. */
  BatchSession openedFrom(ClosingBook previous) {
    return result == null ? this : new BatchSession(manifest, set, OpeningCheck.link(result, previous), reason);
  }

  public Outcome outcome() {
    return result == null ? Outcome.INVALID : Outcome.of(result);
  }

  public ObjectNode report() {
    if (result != null) {
      return ReportWriter.batchReport(result, manifest.sha256(), Build.version(), set);
    }
    return reason != null
        ? ReportWriter.invalidReport(reason)
        : ValidationWriter.validationReport(set, manifest.sha256(), Build.version(), false);
  }
}
