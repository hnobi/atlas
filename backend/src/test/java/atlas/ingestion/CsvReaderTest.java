package atlas.ingestion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class CsvReaderTest {
  private static CsvRecord record(int line, String... fields) {
    return new CsvRecord(line, List.of(fields));
  }

  private static List<CsvRecord> read(String text) throws CsvFormatException {
    return CsvReader.read(text, Integer.MAX_VALUE);
  }

  private static void assertFailsAtLine(int line, String text) {
    assertEquals(line, assertThrows(CsvFormatException.class, () -> read(text)).line());
  }

  @Test
  void readsQuotedFieldsAndKeepsPhysicalLineNumbers() throws CsvFormatException {
    assertEquals(
        List.of(record(1, "a", "b"), record(2, "x,y", "say \"hi\""), record(3, "two\r\nlines", ""), record(5, "", "z")),
        read("a,b\r\n\"x,y\",\"say \"\"hi\"\"\"\r\n\"two\r\nlines\",\r\n,z"));
  }

  @Test
  void aFinalNewlineDoesNotAddARecordButABlankLineDoes() throws CsvFormatException {
    assertEquals(List.of(record(1, "a")), read("a\n"));
    assertEquals(List.of(record(1, "a"), record(2, "")), read("a\n\n"));
    assertEquals(List.of(), read(""));
    assertEquals(List.of(record(1, "a", "")), read("a,"));
  }

  @Test
  void refusesTextWhoseRowsCannotBeTrusted() {
    assertFailsAtLine(2, "a\n\"open\nand never closed");
    assertFailsAtLine(2, "a\n\"x\"y\n");
    assertFailsAtLine(3, "a\nb\nx\"y\n");
    assertFailsAtLine(1, "a\rb\n");
  }

  @Test
  void stopsAtTheLimitWithoutReadingTheRest() throws CsvFormatException {
    assertEquals(List.of(record(1, "a"), record(2, "b")), CsvReader.read("a\nb\n\"never closed", 2));
  }
}
