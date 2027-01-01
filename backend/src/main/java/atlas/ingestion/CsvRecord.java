package atlas.ingestion;

import java.util.List;

/** One record and the physical line it starts on. A quoted newline makes the two counts differ. */
public record CsvRecord(int line, List<String> fields) {
  public CsvRecord {
    fields = List.copyOf(fields);
  }
}
