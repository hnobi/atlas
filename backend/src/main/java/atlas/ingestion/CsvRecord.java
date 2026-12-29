package atlas.ingestion;

import java.util.List;

/** One record and the physical line it starts on. A quoted newline makes the two counts differ. */
record CsvRecord(int line, List<String> fields) {
  CsvRecord {
    fields = List.copyOf(fields);
  }
}
