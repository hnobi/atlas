package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;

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

/** Untrusted JSON. Unknown, repeated or missing fields are errors, so nothing is ignored silently. */
final class StrictJson {
  private static final JsonMapper JSON = JsonMapper.builder()
      .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .build();

  private static final int MAX_SETTINGS_BYTES = 1024 * 1024;

  private StrictJson() {}

  /** For a manifest, policy or calendar. None is ever large, and parsing takes many times its size in memory. */
  static JsonNode settings(byte[] content) {
    require(content.length <= MAX_SETTINGS_BYTES, "A manifest, policy or calendar is larger than 1 MB");
    return parse(content);
  }

  static JsonNode parse(byte[] content) {
    try {
      return JSON.readTree(SourceFile.utf8(content));
    } catch (JsonProcessingException e) {
      JsonLocation at = e.getLocation();
      throw new InvalidInputException("Not valid JSON: " + e.getOriginalMessage()
          + (at == null ? "" : " at line " + at.getLineNr() + ", column " + at.getColumnNr()));
    }
  }

  static void requireOnly(JsonNode node, Set<String> allowed, String where) {
    require(node != null && node.isObject(), where + " must be an object");
    node.fieldNames().forEachRemaining(
        name -> require(allowed.contains(name), where + " has unexpected field " + name));
  }

  static String text(JsonNode node, String field, String where) {
    JsonNode value = node.get(field);
    require(value != null && value.isTextual(), where + "." + field + " must be a string");
    return value.textValue();
  }

  static LocalDate date(JsonNode node, String field, String where) {
    return Formats.date(text(node, field, where), where + "." + field);
  }

  static Instant instant(JsonNode node, String field, String where) {
    return Formats.instant(text(node, field, where), where + "." + field);
  }

  static JsonNode array(JsonNode node, String field, String where) {
    JsonNode value = node.get(field);
    require(value != null && value.isArray(), where + "." + field + " must be an array");
    return value;
  }
}
