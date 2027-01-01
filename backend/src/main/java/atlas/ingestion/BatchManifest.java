package atlas.ingestion;

import java.time.Instant;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * What a manifest says about one file. Export ID and time, row count and coverage are what its source states, and null
 * if it does not. The name and rows are what Atlas saw itself, so a manifest that came from outside has neither.
 */
public record BatchManifest(
    Role role,
    String organisation,
    String book,
    LocalDate session,
    String file,
    String producingSystem,
    @Nullable String exportId,
    @Nullable Instant exportedAt,
    Instant receivedAt,
    String sha256,
    @Nullable Integer rowCount,
    String mappingVersion,
    @Nullable String coverage,
    @Nullable String completeConfirmedBy,
    @Nullable String originalName,
    @Nullable Integer rowsObserved) {
  /** A file cannot have been exported after it arrived, so without an export time the arrival is the latest it can be. */
  Instant exportedBy() {
    return exportedAt == null ? receivedAt : exportedAt;
  }

  public boolean isStatedComplete() {
    return "COMPLETE".equals(coverage);
  }

  /** How many rows to expect, going by what Atlas counted and otherwise by what the source states. */
  @Nullable Integer expectedRows() {
    return rowsObserved == null ? rowCount : rowsObserved;
  }
}
