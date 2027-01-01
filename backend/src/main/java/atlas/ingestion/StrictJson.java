package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import atlas.domain.InvalidInputException;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Untrusted JSON. Unknown, repeated or missing fields are errors, so nothing is ignored silently. */
public final class StrictJson {
  private static final JsonMapper JSON = JsonMapper.builder()
      .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .build();

  private StrictJson() {}

  public static JsonNode parse(byte[] content) {
    try {
      return JSON.readTree(SourceFile.utf8(content));
    } catch (JsonProcessingException e) {
      JsonLocation at = e.getLocation();
      throw new InvalidInputException("Not valid JSON: " + e.getOriginalMessage()
          + (at == null ? "" : " at line " + at.getLineNr() + ", column " + at.getColumnNr()));
    }
  }

  public static void requireOnly(JsonNode node, Set<String> allowed, String where) {
    require(node != null && node.isObject(), where + " must be an object");
    node.fieldNames().forEachRemaining(
        name -> require(allowed.contains(name), where + " has unexpected field " + name));
  }

  public static String text(JsonNode node, String field, String where) {
    JsonNode value = node.get(field);
    require(value != null && value.isTextual(), where + "." + field + " must be a string");
    return value.textValue();
  }

  /** Null if the field is left out. One that is there must say something. */
  public static @Nullable String optionalText(JsonNode node, String field, String where) {
    return node.has(field) ? requireText(text(node, field, where), where + "." + field) : null;
  }

  static LocalDate date(JsonNode node, String field, String where) {
    return Formats.date(text(node, field, where), where + "." + field);
  }

  static Instant instant(JsonNode node, String field, String where) {
    return Formats.instant(text(node, field, where), where + "." + field);
  }

  public static JsonNode array(JsonNode node, String field, String where) {
    JsonNode value = node.get(field);
    require(value != null && value.isArray(), where + "." + field + " must be an array");
    return value;
  }
}
