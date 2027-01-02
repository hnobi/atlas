package atlas.application;

import atlas.domain.CloseResult;
import atlas.ingestion.InputFiles;
import atlas.ingestion.Mandate;
import atlas.ingestion.SourceFile;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The rules a set is checked by, the calculation and the layout of the report. A run keeps the number of its
 * method and is only ever recalculated with that one. Once released, a method must give the same bytes for the
 * same files for ever: a change of any figure, rule or report field needs a new method. See docs/adr/0008.
 */
public interface Method {
  int number();

  /** Whether its sets have to name the FX policies of both closes. */
  default boolean needsFxPolicy() {
    return false;
  }

  /** The settings this method takes from a policy file. It refuses a file with a setting it does not know. */
  Mandate policy(byte[] content);

  /** Arriving files must also keep to today's size limits. Stored ones were accepted under those of their day. */
  ValidationResult validate(SourceFile manifest, InputFiles files, boolean arriving);

  CloseResult calculate(ValidationResult accepted);

  /** The report of a set that was calculated, or of one that was refused. */
  ObjectNode report(BatchSession session);
}
