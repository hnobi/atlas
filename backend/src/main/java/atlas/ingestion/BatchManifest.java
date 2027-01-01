package atlas.ingestion;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a manifest says about one file. Export ID and time, row count and coverage are what its source states, and null
 * if it does not. The name and rows are what Atlas saw itself, so a manifest that came from outside has neither. The
 * original is there if the file was read from another layout.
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
    @Nullable Integer rowsObserved,
    @Nullable Original original) {
  /**
   * The export that the file was made from, its rows without headers and totals, and the mapping that read it. The
   * instruments are the versions it was looked up in, and none if the mapping takes what the export calls them.
   */
  public record Original(String sha256, int rowCount, String mappingSha256, List<String> instruments) {
    public Original {
      instruments = List.copyOf(instruments);
    }
  }

  /** A file cannot have been exported after it arrived, so without an export time the arrival is the latest it can be. */
  Instant exportedBy() {
    return exportedAt == null ? receivedAt : exportedAt;
  }

  public boolean isStatedComplete() {
    return "COMPLETE".equals(coverage);
  }

  /** What the sender sent, whatever its layout. */
  String sentSha256() {
    return original == null ? sha256 : original.sha256();
  }

  /** How many rows to expect, going by what Atlas counted and otherwise by what the source states. */
  @Nullable Integer expectedRows() {
    return rowsObserved == null ? rowCount : rowsObserved;
  }
}
