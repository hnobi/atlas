package atlas.application;

import atlas.domain.CloseResult;
import atlas.domain.ClosingBook;
import atlas.domain.InvalidInputException;
import atlas.domain.OpeningCheck;
import atlas.ingestion.InputFiles;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * One batch set taken as far as it will go. The result is null if the inputs were refused, and the set is
 * null if even the manifest was unusable. The reason explains a refusal that is not in the set's errors.
 */
public record BatchSession(Method method, SourceFile manifest, ValidationResult set, CloseResult result, String reason) {

  /** Judges files outside a book. */
  public static BatchSession run(Method method, Path path, Consumer<String> digests) {
    SourceFile manifest;
    try {
      manifest = SourceFile.read(path);
    } catch (InvalidInputException e) {
      return new BatchSession(method, null, null, null, e.getMessage());
    }
    digests.accept(manifest.sha256());
    return of(method, manifest, InputFiles.in(path.toAbsolutePath().getParent()), true);
  }

  static BatchSession stored(Method method, SourceFile manifest, InputFiles files) {
    return of(method, manifest, files, false);
  }

  private static BatchSession of(Method method, SourceFile manifest, InputFiles files, boolean arriving) {
    ValidationResult set = null;
    try {
      set = method.validate(manifest, files, arriving);
      return new BatchSession(method, manifest, set, set.accepted() ? method.calculate(set) : null, null);
    } catch (InvalidInputException e) {
      return new BatchSession(method, manifest, set, null, e.getMessage());
    }
  }

  /** The same session with its opening book checked against the one before. */
  BatchSession after(BatchSession previous) {
    return openedFrom(previous.result == null ? null : previous.result.closingBook());
  }

  /** Pass null if the previous session produced no figures. */
  BatchSession openedFrom(ClosingBook previous) {
    return result == null ? this
        : new BatchSession(method, manifest, set, OpeningCheck.link(result, previous), reason);
  }

  public Outcome outcome() {
    return result == null ? Outcome.INVALID : Outcome.of(result);
  }

  public ObjectNode report() {
    return method.report(this);
  }
}
