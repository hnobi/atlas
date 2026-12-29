package atlas.ingestion;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** One data row by canonical column. Values are empty if the row had the wrong number of fields. */
public record BatchRow(int number, int line, Map<String, String> values) {
  public BatchRow {
    values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
  }
}
