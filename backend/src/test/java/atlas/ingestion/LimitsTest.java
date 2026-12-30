package atlas.ingestion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import atlas.domain.InvalidInputException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LimitsTest {
  private static final int MB = 1024 * 1024;

  /** The files are kept in memory as they are opened, so refusing them afterwards would be too late. */
  @Test
  void noFileIsOpenedOnceTheSetIsTooLarge() {
    SourceFile large = new SourceFile(new byte[16 * MB], "");
    AtomicInteger opened = new AtomicInteger();
    InputFiles files = Limits.withinSetSize(new SourceFile(new byte[0], ""), name -> {
      opened.incrementAndGet();
      return large;
    });
    for (int i = 0; i < 4; i++) {
      files.open("a"); // Exactly 64 MB.
    }
    for (int i = 0; i < 100; i++) {
      assertThrows(InvalidInputException.class, () -> files.open("b"));
    }
    assertEquals(5, opened.get());
  }

  @Test
  void theManifestCountsToo() {
    InputFiles files = Limits.withinSetSize(new SourceFile(new byte[1], ""), name -> new SourceFile(new byte[64 * MB], ""));
    assertThrows(InvalidInputException.class, () -> files.open("a"));
  }
}
