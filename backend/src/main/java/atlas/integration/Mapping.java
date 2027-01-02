package atlas.integration;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;
import static atlas.ingestion.StrictJson.array;
import static atlas.ingestion.StrictJson.requireOnly;
import static atlas.ingestion.StrictJson.text;

import atlas.domain.InvalidInputException;
import atlas.domain.Security.Scheme;
import atlas.ingestion.CsvReader;
import atlas.ingestion.CsvRecord;
import atlas.ingestion.Role;
import atlas.ingestion.SourceFile;
import atlas.ingestion.StrictJson;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * How to read one kind of export of one source. It is data with a closed list of operations and holds no expressions.
 * Every canonical column has to be named, so one that the export lacks cannot be forgotten silently.
 */
public record Mapping(String name, String version, String source, Role role, Format format, List<String> detect,
    List<Rule> rules) {
  private static final int MAX_HEADER_ROW = 50;
  private static final int MAX_RULES = 20;
  private static final Set<String> FIELDS =
      Set.of("mapping_id", "version", "source", "role", "format", "detect", "columns", "rows");

  /** Lines before the header are ignored. Grouping is null if numbers have none. */
  record Format(char delimiter, Charset encoding, int headerRow, char decimal, @Nullable Character grouping,
      @Nullable Match footer) {}

  /** True for a row that has one of these values in the column. */
  record Match(String column, Set<String> values) {
    boolean fits(Map<String, String> row) {
      return values.contains(row.get(column));
    }
  }

  /**
   * Makes one canonical row from each row it fits, or from all if it names no value. Two rules that fit make two rows.
   * With a column in unlessZero it makes none if that number is zero or empty.
   */
  record Rule(@Nullable Match when, @Nullable String unlessZero, Map<String, Cell> columns) {}

  public enum Kind { TEXT, NUMBER, DATE, TIME, EVENT_ID, SEQUENCE }

  /**
   * What can be said about a canonical column. Choices are the values Atlas knows there, or empty for any text. Optional
   * ones are given together or not at all.
   */
  public record Field(String name, Kind kind, List<String> choices, boolean optional) {}

  public Mapping {
    detect = List.copyOf(detect);
    rules = List.copyOf(rules);
  }

  public static Mapping read(SourceFile file) {
    JsonNode root = StrictJson.parse(file.content());
    requireOnly(root, FIELDS, "mapping");
    String name = text(root, "mapping_id", "mapping");
    require(name.matches("[a-z0-9][a-z0-9-]{0,59}"), "mapping.mapping_id must be lower case letters, digits and hyphens");
    String version = text(root, "version", "mapping");
    require(version.matches("[1-9][0-9]{0,3}"), "mapping.version must be a whole number");
    Role role = role(text(root, "role", "mapping"));
    Format format = format(root.get("format"));
    List<String> detect = texts(root, "detect", "mapping");
    require(!detect.isEmpty(), "mapping.detect must name the columns that tell this export from others");
    Map<String, Cell> shared = root.has("columns") ? cells(root.get("columns"), role, "mapping.columns") : Map.of();
    List<Rule> rules = rules(root, role, shared);
    require(role != Role.PRICES || rules.stream().noneMatch(r -> r.columns().get("instrument_id")
        instanceof Cell.Identified i && i.scheme() == Scheme.ISIN), "mapping cannot find a price by its ISIN, because "
        + "that does not say at which exchange and in which currency it was formed");
    return new Mapping(name, version, requireText(text(root, "source", "mapping"), "mapping.source"), role, format,
        detect, rules);
  }

  public static List<Field> fields(Role role) {
    return role.allColumns().stream().map(c -> new Field(c, c.equals("event_id") ? Kind.EVENT_ID
        : c.equals("sequence") ? Kind.SEQUENCE : Cell.NUMBERS.contains(c) ? Kind.NUMBER
        : Cell.DATES.contains(c) ? Kind.DATE : Cell.TIMES.contains(c) ? Kind.TIME : Kind.TEXT,
        Cell.CHOICES.getOrDefault(c, List.of()), role.extraColumns().contains(c))).toList();
  }

  /** The columns of the file it makes. */
  public List<String> columns() {
    return rules.getFirst().columns().keySet().containsAll(role.allColumns()) ? role.allColumns() : role.columns();
  }

  /** What a manifest calls it. */
  public String label() {
    return name + "/" + version;
  }

  /** Whether the file has the columns that tell this export from others. A file that cannot be read has not. */
  public boolean fits(SourceFile file) {
    try {
      List<CsvRecord> top = CsvReader.read(file, format.encoding(), format.delimiter(), format.headerRow());
      return top.size() == format.headerRow() && top.getLast().fields().containsAll(detect);
    } catch (InvalidInputException e) {
      return false;
    }
  }

  /** Whether it looks instruments up instead of taking what the export calls them. */
  public boolean identifies() {
    return rules.stream().anyMatch(r -> r.columns().get("instrument_id") instanceof Cell.Identified);
  }

  /** Every column of the export that decides something. One that only tells the export from others does not. */
  Set<String> used() {
    Set<String> used = new LinkedHashSet<>();
    if (format.footer() != null) {
      used.add(format.footer().column());
    }
    for (Rule rule : rules) {
      if (rule.when() != null) {
        used.add(rule.when().column());
      }
      if (rule.unlessZero() != null) {
        used.add(rule.unlessZero());
      }
      rule.columns().values().forEach(c -> used.addAll(c.from()));
    }
    return used;
  }

  static Format format(JsonNode node) {
    String where = "mapping.format";
    requireOnly(node, Set.of("delimiter", "encoding", "header_row", "decimal", "grouping", "footer"), where);
    String encoding = text(node, "encoding", where);
    require(Set.of("UTF-8", "WINDOWS-1252").contains(encoding), where + ".encoding must be UTF-8 or WINDOWS-1252");
    JsonNode row = node.get("header_row");
    require(row != null && row.isInt() && row.intValue() >= 1 && row.intValue() <= MAX_HEADER_ROW,
        where + ".header_row must be from 1 to " + MAX_HEADER_ROW);
    char decimal = one(node, "decimal", ".,", where);
    Character grouping = node.has("grouping") ? one(node, "grouping", ".,' ", where) : null;
    require(grouping == null || grouping != decimal, where + ".grouping must differ from the decimal sign");
    return new Format(one(node, "delimiter", ",;\t|", where),
        encoding.equals("UTF-8") ? StandardCharsets.UTF_8 : Charset.forName("windows-1252"), row.intValue(), decimal,
        grouping, node.has("footer") ? match(node.get("footer"), where + ".footer") : null);
  }

  private static char one(JsonNode node, String field, String allowed, String where) {
    String value = text(node, field, where);
    require(value.length() == 1 && allowed.contains(value),
        where + "." + field + " must be one of: " + allowed.replace("\t", "tab").replace(" ", "space"));
    return value.charAt(0);
  }

  private static List<Rule> rules(JsonNode root, Role role, Map<String, Cell> shared) {
    List<Rule> rules = new ArrayList<>();
    if (!root.has("rows")) {
      rules.add(new Rule(null, null, complete(shared, role, "mapping.columns")));
      return rules;
    }
    for (JsonNode node : array(root, "rows", "mapping")) {
      String where = "mapping.rows[" + rules.size() + "]";
      requireOnly(node, Set.of("when", "unless_zero", "columns"), where);
      Map<String, Cell> all = new LinkedHashMap<>(shared);
      cells(node.get("columns"), role, where + ".columns").forEach((column, cell) ->
          require(all.put(column, cell) == null, where + " repeats " + column + ", which all rows share"));
      rules.add(new Rule(match(node.get("when"), where + ".when"),
          StrictJson.optionalText(node, "unless_zero", where), complete(all, role, where)));
    }
    require(!rules.isEmpty() && rules.size() <= MAX_RULES, "mapping.rows must have from 1 to " + MAX_RULES + " entries");
    require(rules.stream().map(r -> r.columns().size()).distinct().count() == 1, "mapping.rows must all have the columns "
        + String.join(", ", role.extraColumns()) + " or none of them");
    return rules;
  }

  private static Map<String, Cell> complete(Map<String, Cell> cells, Role role, String where) {
    boolean more = role.extraColumns().stream().anyMatch(cells::containsKey);
    for (String column : more ? role.allColumns() : role.columns()) {
      require(cells.containsKey(column), where + " says nothing about " + column
          + ". If the export does not have it, write {\"constant\": \"\"}");
    }
    return cells;
  }

  private static Map<String, Cell> cells(JsonNode node, Role role, String where) {
    requireOnly(node, Set.copyOf(role.allColumns()), where);
    Map<String, Cell> cells = new LinkedHashMap<>();
    node.fieldNames().forEachRemaining(c -> cells.put(c, Cell.read(c, node.get(c), where + "." + c)));
    return cells;
  }

  static Match match(JsonNode node, String where) {
    requireOnly(node, Set.of("column", "values"), where);
    List<String> values = texts(node, "values", where);
    require(!values.isEmpty(), where + ".values must name at least one value");
    return new Match(requireText(text(node, "column", where), where + ".column"), distinct(values, where));
  }

  static Set<String> distinct(Collection<String> values, String where) {
    Set<String> set = new LinkedHashSet<>(values);
    require(set.size() == values.size(), where + " names a value twice");
    return set;
  }

  static List<String> texts(JsonNode node, String field, String where) {
    List<String> values = new ArrayList<>();
    for (JsonNode v : array(node, field, where)) {
      require(v.isTextual(), where + "." + field + " must hold strings");
      values.add(v.textValue());
    }
    return values;
  }

  private static Role role(String name) {
    try {
      return Role.valueOf(name);
    } catch (IllegalArgumentException e) {
      throw new InvalidInputException("mapping.role is not a known file role");
    }
  }
}
