package atlas.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.domain.EcbDays;
import atlas.domain.InvalidInputException;
import atlas.ingestion.SourceFile;
import atlas.integration.EcbAnswer.Rate;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Reads an answer recorded from the European Central Bank, and refuses what differs from it. */
class EcbAnswerTest {
  private static final LocalDate FROM = LocalDate.parse("2024-12-20");
  private static final LocalDate TO = LocalDate.parse("2025-01-07");
  private String recorded;

  @BeforeEach
  void load() throws IOException {
    try (InputStream in = getClass().getResourceAsStream("/ecb/2024-12-20-to-2025-01-07.csv")) {
      recorded = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static List<Rate> read(String text) {
    return EcbAnswer.read(SourceFile.of(text.getBytes(StandardCharsets.UTF_8)), List.of("GBP", "USD"), FROM, TO);
  }

  @Test
  void theRecordedAnswerHasBothRatesOfEveryOpenDayAndNoOther() {
    List<Rate> rates = read(recorded);
    assertEquals(20, rates.size());
    for (String quote : List.of("GBP", "USD")) {
      assertEquals(FROM.datesUntil(TO.plusDays(1)).filter(d -> !EcbDays.closed(d)).toList(),
          rates.stream().filter(r -> r.quote().equals(quote)).map(Rate::day).toList());
    }
    Rate pound = rates.stream().filter(r -> r.quote().equals("GBP") && r.day().equals(LocalDate.parse("2025-01-03")))
        .findFirst().orElseThrow();
    assertEquals("0.82993", pound.rate().toPlainString());
    assertEquals(8, pound.row());
    assertEquals(Instant.parse("2025-01-03T13:15:00Z"), pound.observedAt());
  }

  @Test
  void anAnswerWithoutAByteHasNoRates() {
    assertEquals(List.of(), read(""));
  }

  @Test
  void aTimeThatIsNotStatedIsLeftOut() {
    assertTrue(read(recorded.replace("2.15 pm (C.E.T.)", "afternoon")).stream().allMatch(r -> r.observedAt() == null));
    assertNull(read(recorded.replace("2.15 pm", "2.10 pm")).getFirst().observedAt());
  }

  @Test
  void columnsAreFoundByTheirNames() {
    String moved = recorded.lines().map(l -> "x," + l).reduce("", (a, b) -> a + b + "\n");
    assertEquals(20, read(moved).size());
  }

  /** Each changes one thing in the line of the dollar on 2 January, and nothing else. */
  @ParameterizedTest
  @CsvSource({
      "'D,USD,EUR,SP00,A', 'M,USD,EUR,SP00,A', FREQ",
      "'D,USD,EUR,SP00,A', 'D,USD,GBP,SP00,A', CURRENCY_DENOM",
      "'D,USD,EUR,SP00,A', 'D,USD,EUR,EN00,A', EXR_TYPE",
      "'D,USD,EUR,SP00,A', 'D,USD,EUR,SP00,E', EXR_SUFFIX",
      "'1.0321,A', '1.0321,E', OBS_STATUS",
      "'USD,0', 'USD,3', UNIT_MULT",
      "'USD,0', 'GBP,0', another currency",
      "'D,USD,EUR,SP00,A', 'D,CHF,EUR,SP00,A', another currency",
      "2025-01-02, 2025-01-08, not asked for",
      "2025-01-02, 2025-13-02, no usable day",
      "2025-01-02, 2025-01-03, repeats",
      "1.0321, NaN, no usable rate",
      "1.0321, '', no usable rate",
      "1.0321, 0, no usable rate",
      "1.0321, -1.0321, no usable rate",
      "1.0321, 1e3, no usable rate",
      "'USD,0', 'USD,0,more', number of columns"})
  void anythingUnexpectedRefusesTheWholeAnswer(String from, String to, String reason) {
    String line = recorded.lines().filter(l -> l.startsWith("EXR.D.USD") && l.contains("2025-01-02")).findFirst()
        .orElseThrow();
    assertTrue(line.contains(from), line);
    String said = assertThrows(InvalidInputException.class, () -> read(recorded.replace(line, line.replace(from, to))))
        .getMessage();
    assertTrue(said.contains(reason), said);
  }

  @Test
  void aMissingOrRepeatedColumnRefusesIt() {
    assertThrows(InvalidInputException.class, () -> read(recorded.replace("OBS_STATUS", "OTHER")));
    assertThrows(InvalidInputException.class, () -> read(recorded.replace("OBS_CONF", "OBS_VALUE")));
  }
}
