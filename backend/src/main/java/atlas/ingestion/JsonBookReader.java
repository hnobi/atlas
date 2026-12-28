package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import atlas.domain.Book;
import atlas.domain.Control;
import atlas.domain.Event;
import atlas.domain.FxFix;
import atlas.domain.Instrument;
import atlas.domain.InvalidInputException;
import atlas.domain.Policy;
import atlas.domain.Shocks;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads the prevalidated two-date JSON format. The content is untrusted: unknown, repeated or missing
 * fields are errors, so nothing in the file can be ignored without the user knowing.
 */
public final class JsonBookReader {
  private static final JsonMapper JSON = JsonMapper.builder()
      .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .build();

  /** Up to 18 integral digits and 12 decimal places. No exponent, separators or spaces. */
  private static final Pattern DECIMAL = Pattern.compile("[+-]?[0-9]{1,18}(\\.[0-9]{1,12})?");
  private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

  private static final Set<String> BOOK_FIELDS = Set.of("book", "start", "end", "market_source",
      "ledger_source", "control_source", "usd_per_eur", "gbp_per_eur", "opening_cash", "reported_cash",
      "assets", "events", "max_weight", "equity_shock", "usd_shock");
  private static final Set<String> ASSET_FIELDS =
      Set.of("id", "symbol", "opening_units", "reported_units", "prices");

  private JsonBookReader() {}

  public static CloseInput read(byte[] content) {
    JsonNode root = parse(content);
    requireOnly(root, BOOK_FIELDS, "book");
    for (String source : List.of("market_source", "ledger_source", "control_source")) {
      requireText(text(root, source, "book"), "Provenance " + source);
    }

    List<Instrument> instruments = new ArrayList<>();
    Map<String, BigDecimal> reportedUnits = new LinkedHashMap<>();
    Set<String> symbols = new HashSet<>();
    for (JsonNode asset : array(root, "assets", "book")) {
      String where = "assets[" + instruments.size() + "]";
      requireOnly(asset, ASSET_FIELDS, where);
      if (asset.has("symbol")) {
        String symbol = requireText(text(asset, "symbol", where), where + ".symbol");
        // Without a venue this may be one security split in two, which would understate its weight.
        require(symbols.add(symbol), "Symbol is listed under more than one instrument id: " + symbol);
      }
      String id = text(asset, "id", where);
      List<BigDecimal> prices = pair(asset, "prices", where);
      instruments.add(new Instrument(id, decimal(asset, "opening_units", where), prices.get(0), prices.get(1)));
      reportedUnits.put(id, decimal(asset, "reported_units", where)); // Book rejects a repeated id.
    }

    List<Event> events = new ArrayList<>();
    for (JsonNode event : array(root, "events", "book")) {
      events.add(event(event, "events[" + events.size() + "]"));
    }

    List<BigDecimal> usdPerEur = pair(root, "usd_per_eur", "book");
    List<BigDecimal> gbpPerEur = pair(root, "gbp_per_eur", "book");
    Book book = new Book(
        text(root, "book", "book"),
        date(root, "start"),
        date(root, "end"),
        decimal(root, "opening_cash", "book"),
        instruments,
        new FxFix(usdPerEur.get(0), gbpPerEur.get(0)),
        new FxFix(usdPerEur.get(1), gbpPerEur.get(1)),
        events);
    Control control = new Control(decimal(root, "reported_cash", "book"), reportedUnits);
    Policy policy = new Policy(decimal(root, "max_weight", "book"),
        new Shocks(decimal(root, "equity_shock", "book"), decimal(root, "usd_shock", "book")));
    return new CloseInput(book, control, policy);
  }

  private static JsonNode parse(byte[] content) {
    try {
      String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
      return JSON.readTree(text);
    } catch (CharacterCodingException e) {
      throw new InvalidInputException("File is not valid UTF-8");
    } catch (JsonProcessingException e) {
      JsonLocation at = e.getLocation();
      throw new InvalidInputException("Not valid JSON: " + e.getOriginalMessage()
          + (at == null ? "" : " at line " + at.getLineNr() + ", column " + at.getColumnNr()));
    }
  }

  private static Event event(JsonNode node, String where) {
    require(node.isObject(), where + " must be an object");
    String type = text(node, "type", where);
    switch (type) {
      case "FLOW" -> {
        requireOnly(node, Set.of("id", "type", "amount"), where);
        return new Event.Flow(text(node, "id", where), decimal(node, "amount", where));
      }
      case "TRADE" -> {
        requireOnly(node, Set.of("id", "type", "asset", "units", "price", "fee"), where);
        return new Event.Trade(text(node, "id", where), text(node, "asset", where),
            decimal(node, "units", where), decimal(node, "price", where), decimal(node, "fee", where));
      }
      case "INCOME" -> {
        requireOnly(node, Set.of("id", "type", "asset", "amount"), where);
        return new Event.Income(text(node, "id", where), text(node, "asset", where),
            decimal(node, "amount", where));
      }
      default -> throw new InvalidInputException(where + " has unsupported type " + type);
    }
  }

  private static void requireOnly(JsonNode node, Set<String> allowed, String where) {
    require(node.isObject(), where + " must be an object");
    node.fieldNames().forEachRemaining(
        name -> require(allowed.contains(name), where + " has unexpected field " + name));
  }

  private static String text(JsonNode node, String field, String where) {
    JsonNode value = node.get(field);
    require(value != null && value.isTextual(), where + "." + field + " must be a string");
    return value.textValue();
  }

  private static BigDecimal decimal(JsonNode node, String field, String where) {
    return decimal(node.get(field), where + "." + field);
  }

  private static BigDecimal decimal(JsonNode value, String where) {
    require(value != null && value.isTextual() && DECIMAL.matcher(value.textValue()).matches(),
        where + " must be a decimal string with at most 18 integral digits and 12 decimal places");
    return new BigDecimal(value.textValue());
  }

  private static LocalDate date(JsonNode node, String field) {
    String value = text(node, field, "book");
    try {
      require(DATE.matcher(value).matches(), "book." + field + " must be YYYY-MM-DD");
      return LocalDate.parse(value);
    } catch (DateTimeParseException e) {
      throw new InvalidInputException("book." + field + " is not a real date");
    }
  }

  private static JsonNode array(JsonNode node, String field, String where) {
    JsonNode value = node.get(field);
    require(value != null && value.isArray(), where + "." + field + " must be an array");
    return value;
  }

  /** The opening value, then the closing value. */
  private static List<BigDecimal> pair(JsonNode node, String field, String where) {
    JsonNode value = array(node, field, where);
    require(value.size() == 2, where + "." + field + " must hold an opening and a closing value");
    return List.of(decimal(value.get(0), where + "." + field + "[0]"),
        decimal(value.get(1), where + "." + field + "[1]"));
  }
}
