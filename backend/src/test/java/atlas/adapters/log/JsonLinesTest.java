package atlas.adapters.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonLinesTest {
  /** A line break or a quote in a message must not look like a second entry. */
  @Test
  void anEntryIsOneLineAndAnExceptionShowsNoMessage() throws Exception {
    Exception failure = new IllegalStateException("units 1234", new RuntimeException("price 56.78"));
    LoggingEvent event = new LoggingEvent("here", new LoggerContext().getLogger("atlas.Example"), Level.WARN,
        "one\n{\"severity\":\"INFO\"} {}", failure, new Object[] {"two"});
    event.setMDCPropertyMap(Map.of("trace", "t-1"));

    String text = new String(new JsonLines().encode(event), StandardCharsets.UTF_8);
    assertEquals(text.length() - 1, text.indexOf('\n'));
    JsonNode line = new ObjectMapper().readTree(text);
    assertEquals("WARNING", line.get("severity").asText());
    assertEquals("one\n{\"severity\":\"INFO\"} two", line.get("message").asText());
    assertEquals("t-1", line.get("trace").asText());
    assertEquals("java.lang.RuntimeException", line.get("causes").get(1).get("type").asText());
    assertTrue(line.get("causes").get(0).get("at").get(0).asText().contains("JsonLinesTest"));
    assertFalse(text.contains("1234") || text.contains("56.78"));
  }
}
