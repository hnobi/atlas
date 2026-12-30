package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;

/**
 * How much Atlas takes in at once. Checked only where files arrive: what was accepted once must stay readable and
 * give the same figures, whatever a later version would accept.
 */
public final class Limits {
  /**
   * For all files of a set together. The largest book the contract asks to be measured has 10,000 holdings, which is
   * about 50,000 rows and its events. Every row may be wrong in several ways, and each error is kept.
   */
  private static final int MAX_ROWS = 100_000;
  private static final int MAX_SETTINGS_BYTES = 1024 * 1024;

  private Limits() {}

  /** For a manifest, policy or calendar. None is ever large, and parsing takes many times its size in memory. */
  public static void requireSettings(SourceFile file) {
    require(file.content().length <= MAX_SETTINGS_BYTES, "A manifest, policy or calendar is larger than 1 MB");
  }

  static void requireRows(RunManifest manifest) {
    require(manifest.batches().stream().mapToLong(BatchManifest::rowCount).sum() <= MAX_ROWS,
        "The files of one set may have at most " + MAX_ROWS + " rows together");
  }
}
