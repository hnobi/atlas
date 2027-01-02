package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * How much Atlas takes in at once. Checked only where files arrive: what was accepted once must stay readable and
 * give the same figures, whatever a later version would accept.
 */
public final class Limits {
  /**
   * For all files of a set together. The largest book the contract asks to be measured has 10,000 holdings, which is
   * about 50,000 rows and its events. Every row may be wrong in several ways, and each error is kept.
   */
  public static final int MAX_ROWS = 100_000;
  private static final int MAX_SETTINGS_BYTES = 1024 * 1024;
  /** All files of a set are held in memory at once. The server refuses a larger upload as well. */
  public static final int MAX_SET_BYTES = 64 * 1024 * 1024;

  private Limits() {}

  /** For a manifest, policy, FX policy or calendar. None is ever large, and parsing takes many times its size in memory. */
  public static void requireSettings(SourceFile file) {
    require(file.content().length <= MAX_SETTINGS_BYTES, "A manifest, policy or calendar is larger than 1 MB");
  }

  /** Stops opening files once the set is too large, so the rest are never read. */
  static InputFiles withinSetSize(SourceFile manifest, InputFiles files) {
    AtomicLong total = new AtomicLong(manifest.content().length);
    return name -> {
      requireSetSize(total.get());
      SourceFile file = files.open(name);
      requireSetSize(total.addAndGet(file.content().length));
      return file;
    };
  }

  private static void requireSetSize(long bytes) {
    require(bytes <= MAX_SET_BYTES, "The files of one set are larger than 64 MB together");
  }

  static void requireRows(RunManifest manifest) {
    require(manifest.batches().stream().map(BatchManifest::expectedRows).filter(Objects::nonNull)
            .mapToLong(Integer::longValue).sum() <= MAX_ROWS,
        "The files of one set may have at most " + MAX_ROWS + " rows together");
  }
}
