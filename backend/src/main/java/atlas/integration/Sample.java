package atlas.integration;

import atlas.ingestion.CsvRecord;
import atlas.ingestion.SourceFile;
import atlas.ingestion.StrictJson;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** What an export holds, for somebody who is still writing its mapping. Only the format has to be complete. */
public record Sample(List<Column> columns, int rows) {
  private static final int MOST_VALUES = 50;

  /** Different values in the order of the file, without empty ones. */
  public record Column(String name, List<String> values, boolean more) {}

  public Sample {
    columns = List.copyOf(columns);
  }

  public static Sample of(SourceFile definition, SourceFile export) {
    JsonNode root = StrictJson.parse(definition.content());
    Mapping.Format format = Mapping.format(root.get("format"));
    List<CsvRecord> records = Reading.records(format, export);
    List<String> header = records.get(format.headerRow() - 1).fields();
    List<Set<String>> values = new ArrayList<>();
    header.forEach(h -> values.add(new LinkedHashSet<>()));
    for (CsvRecord record : records.subList(format.headerRow(), records.size())) {
      List<String> cells = record.fields();
      for (int i = 0; i < Math.min(cells.size(), header.size()); i++) {
        if (!cells.get(i).isEmpty() && values.get(i).size() <= MOST_VALUES && !cells.equals(header)) {
          values.get(i).add(cells.get(i));
        }
      }
    }
    List<Column> columns = new ArrayList<>();
    for (int i = 0; i < header.size(); i++) {
      columns.add(new Column(header.get(i), values.get(i).stream().limit(MOST_VALUES).toList(),
          values.get(i).size() > MOST_VALUES));
    }
    return new Sample(columns, records.size() - format.headerRow());
  }
}
