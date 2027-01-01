package atlas.integration;

import static atlas.domain.InvalidInputException.require;

import atlas.domain.InvalidInputException;
import atlas.domain.Securities;
import atlas.domain.Security.Name;
import atlas.ingestion.CsvReader;
import atlas.ingestion.CsvRecord;
import atlas.ingestion.Limits;
import atlas.ingestion.SourceFile;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * An export as a mapping reads it. Nothing is left out silently: each of its rows has become canonical rows, was
 * rejected, or was passed over for a reason that is named. The result is only usable if no row was rejected.
 */
public record Reading(List<String> columns, List<String> unused, List<Row> rows, SourceFile result,
    List<Integer> origins, List<Securities.Version> instruments, List<Unresolved> unresolved) {
  /**
   * What instruments are looked up in. The session is null for a sample that belongs to none, and the zone is that of
   * the exchange.
   */
  public record Context(Securities known, @Nullable LocalDate session, ZoneId zone) {
    public static final Context NONE = new Context(Securities.NONE, null, ZoneOffset.UTC);
  }

  /** A name in the export that leads to no instrument on this day, or to several. */
  public record Unresolved(int row, Name name, LocalDate day, boolean several) {}

  /** Counted from 1 after the header. */
  public record Row(int number, int line, List<String> cells, List<Map<String, String>> results,
      List<Cause> causes, @Nullable String skipped) {}

  /** Why a row was rejected. The column is the canonical one, or the one of the export if no rule fits. */
  public record Cause(@Nullable String column, String message) {}

  public Reading {
    columns = List.copyOf(columns);
    unused = List.copyOf(unused);
    rows = List.copyOf(rows);
    origins = List.copyOf(origins);
    instruments = List.copyOf(instruments);
    unresolved = List.copyOf(unresolved);
  }

  public List<Row> rejected() {
    return rows.stream().filter(r -> !r.causes().isEmpty()).toList();
  }

  public List<Row> skipped() {
    return rows.stream().filter(r -> r.skipped() != null).toList();
  }

  /** What a source would count: no headers, totals or empty lines. */
  public int dataRows() {
    return rows.size() - skipped().size();
  }

  public static Reading of(Mapping mapping, SourceFile file, Context context) {
    Mapping.Format format = mapping.format();
    List<CsvRecord> records = records(mapping.format(), file);
    List<String> header = records.get(format.headerRow() - 1).fields();
    Set<String> used = mapping.used();
    Set<String> needed = new LinkedHashSet<>(mapping.detect());
    needed.addAll(used);
    for (String column : needed) {
      long times = header.stream().filter(column::equals).count();
      require(times > 0, "The export has no column " + column + ", which its mapping " + mapping.label() + " needs");
      require(times == 1, "The export has the column " + column + " more than once");
    }
    List<Row> rows = new ArrayList<>();
    List<Integer> origins = new ArrayList<>();
    Map<List<String>, Integer> seen = new HashMap<>();
    Resolver resolver = new Resolver(mapping, context);
    StringBuilder out = new StringBuilder(line(mapping.role().columns()));
    for (CsvRecord record : records.subList(format.headerRow(), records.size())) {
      int number = rows.size() + 1;
      List<String> cells = record.fields();
      Map<String, String> values = new LinkedHashMap<>();
      String skipped = cells.equals(List.of("")) ? "Empty line" : cells.equals(header) ? "Repeated header" : null;
      List<Cause> causes = new ArrayList<>();
      List<Map<String, String>> results = new ArrayList<>();
      if (skipped == null && cells.size() != header.size()) {
        causes.add(new Cause(null, "Row must have " + header.size() + " fields"));
      } else if (skipped == null) {
        for (int i = 0; i < cells.size(); i++) {
          values.put(header.get(i), cells.get(i));
        }
        if (format.footer() != null && format.footer().fits(values)) {
          skipped = "Total";
        } else {
          int occurrence = seen.merge(cells, 1, Integer::sum);
          results.addAll(apply(mapping, values, occurrence, origins.size(), causes, resolver.at(number)));
        }
      }
      if (causes.isEmpty()) {
        results.forEach(r -> out.append(line(mapping.role().columns().stream().map(r::get).toList())));
        results.forEach(r -> origins.add(number));
      } else {
        results.clear();
      }
      require(origins.size() <= Limits.MAX_ROWS && out.length() <= SourceFile.MAX_BYTES,
          "The mapping makes more rows from this export than Atlas takes");
      rows.add(new Row(number, record.line(), cells, results, causes, skipped));
    }
    return new Reading(header, header.stream().filter(c -> !used.contains(c)).toList(), rows,
        SourceFile.of(out.toString().getBytes(StandardCharsets.UTF_8)), origins, resolver.used(), resolver.unresolved());
  }

  /** One row of an export with the names of its columns. */
  public static Row original(Mapping mapping, SourceFile file, int number) {
    List<CsvRecord> records = records(mapping.format(), file);
    CsvRecord record = records.get(mapping.format().headerRow() + number - 1);
    return new Row(number, record.line(), record.fields(), List.of(), List.of(), null);
  }

  public static List<String> columns(Mapping mapping, SourceFile file) {
    return records(mapping.format(), file).get(mapping.format().headerRow() - 1).fields();
  }

  static List<CsvRecord> records(Mapping.Format format, SourceFile file) {
    int most = format.headerRow() + Limits.MAX_ROWS;
    List<CsvRecord> records = CsvReader.read(file, format.encoding(), format.delimiter(), most + 1);
    require(records.size() >= format.headerRow(), "The export ends before its header");
    require(records.size() <= most, "The export has more than " + Limits.MAX_ROWS + " rows");
    return records;
  }

  private static List<Map<String, String>> apply(Mapping mapping, Map<String, String> values, int occurrence,
      int before, List<Cause> causes, Resolver resolver) {
    List<Map<String, String>> results = new ArrayList<>();
    boolean known = false;
    for (Mapping.Rule rule : mapping.rules()) {
      if (rule.when() != null && !rule.when().fits(values)) {
        continue;
      }
      known = true;
      try {
        if (rule.unlessZero() != null
            && Cell.Number.isZero(Cell.Number.plain(values.get(rule.unlessZero()), mapping.format()))) {
          continue;
        }
      } catch (InvalidInputException e) {
        causes.add(new Cause(rule.unlessZero(), e.getMessage()));
        continue;
      }
      Cell.Row row = new Cell.Row(values, mapping.format(), occurrence, before + results.size() + 1);
      Map<String, String> made = new LinkedHashMap<>();
      for (String column : mapping.role().columns()) {
        try {
          made.put(column, rule.columns().get(column).make(row));
        } catch (InvalidInputException e) {
          causes.add(new Cause(column, e.getMessage()));
        }
      }
      if (rule.columns().get("instrument_id") instanceof Cell.Identified cell) {
        try {
          made.put("instrument_id", resolver.find(cell, row, made));
        } catch (InvalidInputException e) {
          causes.add(new Cause("instrument_id", e.getMessage()));
        }
      }
      results.add(made);
    }
    if (!known) {
      causes.add(new Cause(mapping.rules().getFirst().when().column(),
          "No rule of the mapping covers this kind of row, so nobody has decided what it means"));
    } else if (results.isEmpty() && causes.isEmpty()) {
      causes.add(new Cause(null, "The mapping makes nothing from this row"));
    }
    return results;
  }

  private static String line(List<String> cells) {
    return cells.stream().map(Reading::quoted).collect(Collectors.joining(",", "", "\n"));
  }

  private static String quoted(String cell) {
    return cell.chars().anyMatch(c -> c == ',' || c == '"' || c == '\r' || c == '\n')
        ? '"' + cell.replace("\"", "\"\"") + '"' : cell;
  }
}
