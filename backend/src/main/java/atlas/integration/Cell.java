package atlas.integration;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;
import static atlas.ingestion.StrictJson.requireOnly;
import static atlas.ingestion.StrictJson.text;

import atlas.domain.InvalidInputException;
import atlas.domain.Security.Scheme;
import atlas.ingestion.Formats;
import atlas.ingestion.SourceFile;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * How one canonical cell is made. These are all the operations there are. A cell that the export left empty stays
 * empty, and the validator decides whether it may be. Messages never repeat a value, which may be private.
 */
sealed interface Cell {
  int MAX_CONSTANT = 200;
  Set<String> NUMBERS = Set.of("units", "price", "fee", "amount", "other_amount", "raw_close", "rate", "book_value_gbp",
      "net_flow_gbp", "pnl_gbp");
  Set<String> DATES = Set.of("as_of", "session_date", "valid_from", "valid_to");
  Set<String> TIMES = Set.of("occurred_at", "observed_at", "available_at");

  /** For a person to choose from. The validator judges what a file says, also if it is none of these. */
  Map<String, List<String>> CHOICES = Map.of(
      "type", List.of("FLOW", "TRADE", "INCOME", "FEE", "TAX", "INTEREST", "CONVERSION"),
      "basis", List.of("TRADE_DATE", "SETTLED"));

  /** One row of the export, and what is known about its place in the file. */
  record Row(Map<String, String> values, Mapping.Format format, int occurrence, int position) {
    String at(String column) {
      return values.get(column);
    }
  }

  /** The columns of the export that it needs. */
  List<String> from();

  /** Throws InvalidInputException if nobody has decided what the row means. */
  String make(Row row);

  record Constant(String value) implements Cell {
    @Override
    public List<String> from() {
      return List.of();
    }

    @Override
    public String make(Row row) {
      return value;
    }
  }

  /** The text as it is, or what the list of values says. */
  record Text(String column, @Nullable Map<String, String> values, String suffix) implements Cell {
    @Override
    public List<String> from() {
      return List.of(column);
    }

    @Override
    public String make(Row row) {
      String text = row.at(column);
      if (values != null) {
        String known = values.get(text);
        require(known != null, "The mapping does not say what this value means");
        return known;
      }
      return text.isEmpty() ? "" : text + suffix;
    }
  }

  /** The digits stay as they are, so nothing is rounded. */
  record Number(String column, @Nullable Sign sign) implements Cell {
    @Override
    public List<String> from() {
      return sign == null || sign.column() == null ? List.of(column) : List.of(column, sign.column());
    }

    @Override
    public String make(Row row) {
      String plain = plain(row.at(column), row.format());
      if (sign == null || plain.isEmpty()) {
        return plain;
      }
      require(!plain.startsWith("-"), "The mapping takes the sign from elsewhere, but this number has one");
      boolean negative = sign.column() == null || sign.negative().contains(row.at(sign.column()));
      require(negative || sign.positive().contains(row.at(sign.column())),
          "The mapping does not say which sign this row has");
      return negative && !isZero(plain) ? "-" + plain : plain;
    }

    static boolean isZero(String plain) {
      return plain.isEmpty() || Formats.decimal(plain, "Number").signum() == 0;
    }

    static String plain(String text, Mapping.Format format) {
      if (text.isEmpty()) {
        return "";
      }
      StringBuilder plain = new StringBuilder();
      int whole = text.indexOf(format.decimal()) < 0 ? text.length() : text.indexOf(format.decimal());
      String digits = text.substring(0, whole);
      if (format.grouping() != null && digits.indexOf(format.grouping()) >= 0) {
        String group = "\\x{" + Integer.toHexString(format.grouping()) + "}";
        require(digits.matches("[+-]?[0-9]{1,3}(" + group + "[0-9]{3})+"), "This number is not grouped in thousands");
        digits = digits.replace(String.valueOf(format.grouping()), "");
      }
      plain.append(digits.startsWith("+") ? digits.substring(1) : digits);
      if (whole < text.length()) {
        plain.append('.').append(text, whole + 1, text.length());
      }
      Formats.decimal(plain.toString(), "Number");
      return plain.toString();
    }
  }

  /** From the value of a column, or always negative if it names none. */
  record Sign(@Nullable String column, Set<String> positive, Set<String> negative) {}

  record Day(String column, DateTimeFormatter pattern) implements Cell {
    @Override
    public List<String> from() {
      return List.of(column);
    }

    @Override
    public String make(Row row) {
      String text = row.at(column);
      try {
        return text.isEmpty() ? "" : LocalDate.parse(text, pattern).toString();
      } catch (DateTimeException e) {
        throw new InvalidInputException("This date does not have the pattern of the mapping");
      }
    }
  }

  /** The zone is null if the export states the offset from UTC itself. Several columns are joined with a space. */
  record Moment(List<String> columns, DateTimeFormatter pattern, @Nullable ZoneId zone) implements Cell {
    @Override
    public List<String> from() {
      return columns;
    }

    @Override
    public String make(Row row) {
      String text = columns.stream().map(row::at).collect(Collectors.joining(" "));
      if (text.isBlank()) {
        return "";
      }
      try {
        if (zone == null) {
          return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.parse(text, pattern));
        }
        LocalDateTime local = LocalDateTime.parse(text, pattern);
        List<ZoneOffset> offsets = zone.getRules().getValidOffsets(local);
        require(offsets.size() == 1, offsets.isEmpty() ? "The clocks went forward over this time, so it never was"
            : "The clocks went back, so this time was twice");
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(local.atOffset(offsets.getFirst()));
      } catch (DateTimeException e) {
        throw new InvalidInputException("This time does not have the pattern of the mapping");
      }
    }
  }

  /**
   * Looks the instrument up by what the export calls it. Here it is only that name. The reading finds the instrument,
   * because that needs the date of the row. The venue is null if the identifier does not need one.
   */
  record Identified(Scheme scheme, String column, @Nullable Cell venue) implements Cell {
    @Override
    public List<String> from() {
      return venue == null || venue.from().isEmpty() ? List.of(column) : List.of(column, venue.from().getFirst());
    }

    @Override
    public String make(Row row) {
      return row.at(column);
    }
  }

  /**
   * For an export without event IDs. The same row gets the same ID in the next export, and a second equal row another
   * one. The ID says that it is derived.
   */
  record Derived(String suffix) implements Cell {
    @Override
    public List<String> from() {
      return List.of();
    }

    @Override
    public String make(Row row) {
      // The lengths keep "a, bc" and "ab, c" apart.
      String content = row.values().values().stream().map(v -> v.length() + ":" + v).collect(Collectors.joining());
      return "derived-" + SourceFile.of(content.getBytes(StandardCharsets.UTF_8)).sha256()
          .substring(0, 24) + "-" + row.occurrence() + suffix;
    }
  }

  /** Events happened in the order in which the export lists them. That is for the people who agree to the mapping. */
  record Order() implements Cell {
    @Override
    public List<String> from() {
      return List.of();
    }

    @Override
    public String make(Row row) {
      return String.valueOf(row.position());
    }
  }

  static Cell read(String target, JsonNode node, String where) {
    require(node.isObject(), where + " must be an object");
    if (node.has("constant")) {
      requireOnly(node, Set.of("constant"), where);
      String value = text(node, "constant", where);
      require(value.length() <= MAX_CONSTANT, where + ".constant is too long");
      if (!value.isEmpty() && NUMBERS.contains(target)) {
        Formats.decimal(value, where + ".constant");
      }
      require(value.isEmpty() || !DATES.contains(target) && !TIMES.contains(target),
          where + " must come from the export, because a fixed date is not evidence");
      return new Constant(value);
    }
    if (target.equals("instrument_id") && node.has("identifier")) {
      requireOnly(node, Set.of("identifier", "from", "venue"), where);
      return identified(node, where);
    }
    if (target.equals("sequence") && node.has("row_order")) {
      requireOnly(node, Set.of("row_order"), where);
      require(node.get("row_order").asText().equals("AS_LISTED"), where + ".row_order must be AS_LISTED");
      return new Order();
    }
    if (target.equals("event_id") && node.has("derived")) {
      requireOnly(node, Set.of("derived", "suffix"), where);
      require(node.get("derived").isBoolean() && node.get("derived").booleanValue(), where + ".derived must be true");
      return new Derived(suffix(node, where));
    }
    if (NUMBERS.contains(target)) {
      requireOnly(node, Set.of("from", "sign", "sign_from", "positive", "negative"), where);
      return new Number(column(node, "from", where), sign(node, where));
    }
    if (DATES.contains(target)) {
      requireOnly(node, Set.of("from", "pattern"), where);
      LocalDate sample = LocalDate.of(2031, 11, 23);
      DateTimeFormatter pattern = pattern(node, where);
      try {
        require(LocalDate.parse(pattern.format(sample), pattern).equals(sample), where + ".pattern loses a part of the date");
      } catch (DateTimeException e) {
        throw new InvalidInputException(where + ".pattern is not that of a date");
      }
      return new Day(column(node, "from", where), pattern);
    }
    if (TIMES.contains(target)) {
      return moment(node, where);
    }
    requireOnly(node, target.equals("event_id") ? Set.of("from", "suffix") : Set.of("from", "values"), where);
    return new Text(column(node, "from", where), node.has("values") ? lookup(node.get("values"), where) : null,
        suffix(node, where));
  }

  private static Identified identified(JsonNode node, String where) {
    String name = text(node, "identifier", where);
    require(Arrays.stream(Scheme.values()).anyMatch(s -> s.name().equals(name)),
        where + ".identifier must be one of " + List.of(Scheme.values()));
    Scheme scheme = Scheme.valueOf(name);
    require(node.has("venue") == (scheme == Scheme.TICKER),
        where + " needs a venue for a ticker, and for nothing else");
    Cell venue = node.has("venue") ? read("venue", node.get("venue"), where + ".venue") : null;
    require(!(venue instanceof Constant c) || !c.value().isEmpty(), where + ".venue must not be empty");
    return new Identified(scheme, column(node, "from", where), venue);
  }

  private static Moment moment(JsonNode node, String where) {
    requireOnly(node, Set.of("from", "pattern", "zone"), where);
    List<String> columns = node.path("from").isArray() ? Mapping.texts(node, "from", where)
        : List.of(column(node, "from", where));
    require(!columns.isEmpty(), where + ".from must name a column");
    DateTimeFormatter pattern = pattern(node, where);
    boolean offset = text(node, "pattern", where).contains("X");
    require(offset != node.has("zone"), where + " needs a zone, or a pattern with the offset from UTC, and not both");
    OffsetDateTime sample = OffsetDateTime.of(2031, 11, 23, 14, 35, 0, 0, ZoneOffset.ofHours(2));
    try {
      String shown = pattern.format(sample);
      require(offset ? OffsetDateTime.parse(shown, pattern).equals(sample)
          : LocalDateTime.parse(shown, pattern).equals(sample.toLocalDateTime()), where + ".pattern loses a part of the time");
      // Only places have clock changes. A fixed offset would hide that the export's times change with the season.
      ZoneId zone = offset ? null : ZoneId.of(text(node, "zone", where));
      require(zone == null || zone.getId().contains("/") || zone.getId().equals("UTC"),
          where + ".zone must be a place such as Europe/London, or UTC");
      return new Moment(List.copyOf(columns), pattern, zone);
    } catch (DateTimeException e) {
      throw new InvalidInputException(where + " does not have a pattern and zone of a time");
    }
  }

  private static DateTimeFormatter pattern(JsonNode node, String where) {
    String pattern = text(node, "pattern", where);
    require(pattern.length() <= 40 && pattern.matches("([yMdHhmsSaX]|[-/.:, ]|'T')+"), where
        + ".pattern may only hold the letters of a date and time, such as dd/MM/yyyy HH:mm:ss");
    try {
      // "u" is the year as it is, where "y" would also need an era.
      return DateTimeFormatter.ofPattern(pattern.replace('y', 'u'), Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT);
    } catch (IllegalArgumentException e) {
      throw new InvalidInputException(where + ".pattern is not one of a date and time");
    }
  }

  private static @Nullable Sign sign(JsonNode node, String where) {
    if (node.has("sign")) {
      require(!node.has("sign_from") && !node.has("positive") && !node.has("negative")
          && text(node, "sign", where).equals("NEGATIVE"), where + ".sign must be NEGATIVE and stand alone");
      return new Sign(null, Set.of(), Set.of());
    }
    if (!node.has("sign_from")) {
      require(!node.has("positive") && !node.has("negative"), where + " needs sign_from");
      return null;
    }
    Set<String> positive = Mapping.distinct(Mapping.texts(node, "positive", where), where);
    Set<String> negative = Mapping.distinct(Mapping.texts(node, "negative", where), where);
    require(!positive.isEmpty() && !negative.isEmpty(), where + " must name the values of both signs");
    Set<String> both = new LinkedHashSet<>(positive);
    both.retainAll(negative);
    require(both.isEmpty(), where + " gives one value both signs");
    return new Sign(column(node, "sign_from", where), positive, negative);
  }

  private static Map<String, String> lookup(JsonNode node, String where) {
    require(node.isObject() && !node.isEmpty(), where + ".values must name at least one value");
    Map<String, String> values = new LinkedHashMap<>();
    node.fieldNames().forEachRemaining(v -> {
      String to = text(node, v, where + ".values");
      require(to.length() <= MAX_CONSTANT, where + ".values holds a text that is too long");
      values.put(v, to);
    });
    return values;
  }

  private static String suffix(JsonNode node, String where) {
    if (!node.has("suffix")) {
      return "";
    }
    String suffix = text(node, "suffix", where);
    require(suffix.matches("-[A-Za-z0-9-]{1,20}"), where + ".suffix must look like -tax");
    return suffix;
  }

  private static String column(JsonNode node, String field, String where) {
    return requireText(text(node, field, where), where + "." + field);
  }
}
