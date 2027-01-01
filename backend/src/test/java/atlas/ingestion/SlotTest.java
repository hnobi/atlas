package atlas.ingestion;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a file is, told from the file alone. */
class SlotTest {
  private static final Path EXAMPLE = Path.of("..", "example");
  private static final LocalDate OPENING = LocalDate.of(2025, 1, 2);
  private static final LocalDate CLOSING = LocalDate.of(2025, 1, 3);
  private static final List<Slot> SLOTS = Slot.of(OPENING, CLOSING, true);

  private static Slot.Found find(String text) {
    return Slot.find(SourceFile.of(text.getBytes(StandardCharsets.UTF_8)), SLOTS);
  }

  /** The manifest says what each file is, and the file has to say the same. */
  @ParameterizedTest
  @ValueSource(strings = {"batches", "batches-valuation-break"})
  void everyExampleFileIsRecognised(String folder) {
    RunManifest set = BatchValidator.manifest(SourceFile.read(EXAMPLE.resolve(folder).resolve("manifest.json")), false);
    for (BatchManifest b : set.batches()) {
      assertEquals(List.of(new Slot(b.role(), b.session())),
          Slot.find(SourceFile.read(EXAMPLE.resolve(folder).resolve(b.file())), SLOTS).slots(), b.file());
    }
  }

  @Test
  void aFileWithoutRowsMayBeEitherSide() {
    assertEquals(List.of(new Slot(Role.OPENING_POSITIONS, OPENING), new Slot(Role.CONTROL_POSITIONS, CLOSING)),
        find("as_of,instrument_id,units\n").slots());
    assertEquals(List.of(new Slot(Role.ACTIONS, CLOSING)),
        find("source_id,action_type,instrument_id,session_date\r\n").slots());
  }

  @Test
  void anotherDateFitsNowhere() {
    Slot.Found found = find("as_of,instrument_id,units\n2025-01-06,US0378331005,100\n");
    assertEquals(List.of(), found.slots());
    assertEquals(LocalDate.of(2025, 1, 6), found.date());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "a,b\n", "as_of,instrument_id\n", "as_of,instrument_id,units,units\n", "\"as_of\n", "{}"})
  void otherColumnsAreNotKnown(String text) {
    assertFalse(find(text).knownColumns());
  }

  @Test
  void theValuationHasAPlaceOnlyIfThePolicyComparesIt() {
    assertEquals(12, SLOTS.size());
    assertEquals(SLOTS.subList(0, 11), Slot.of(OPENING, CLOSING, false));
  }

  @Test
  void aWrittenManifestReadsTheSame() {
    for (String folder : List.of("batches", "batches-valuation-break")) {
      RunManifest set =
          BatchValidator.manifest(SourceFile.read(EXAMPLE.resolve(folder).resolve("manifest.json")), false);
      assertEquals(set, RunManifest.read(set.write().content()));
      assertArrayEquals(set.write().content(), set.write().content());
    }
  }
}
