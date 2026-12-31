package atlas.adapters.log;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.core.encoder.EncoderBase;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;

/**
 * One JSON object per line, for a hosting platform that collects logs. Of an exception it gives types and places
 * and no message, because a message can contain input data.
 */
public final class JsonLines extends EncoderBase<ILoggingEvent> {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int PLACES = 15;

  @Override
  public byte[] headerBytes() {
    return new byte[0];
  }

  @Override
  public byte[] footerBytes() {
    return new byte[0];
  }

  @Override
  public byte[] encode(ILoggingEvent event) {
    ObjectNode line = JSON.createObjectNode()
        .put("time", event.getInstant().toString())
        .put("severity", severity(event.getLevel().toString()))
        .put("logger", event.getLoggerName())
        .put("trace", event.getMDCPropertyMap().get("trace"))
        .put("message", event.getFormattedMessage());
    if (event.getThrowableProxy() != null) {
      ArrayNode causes = line.putArray("causes");
      int depth = 0;
      for (IThrowableProxy t = event.getThrowableProxy(); t != null && depth < 10; t = t.getCause(), depth++) {
        ArrayNode places = causes.addObject().put("type", t.getClassName()).putArray("at");
        StackTraceElementProxy[] stack = t.getStackTraceElementProxyArray();
        for (int i = 0; i < Math.min(PLACES, stack.length); i++) {
          places.add(stack[i].getStackTraceElement().toString());
        }
      }
    }
    return (line + "\n").getBytes(StandardCharsets.UTF_8);
  }

  /** The names that log collectors share with syslog. */
  private static String severity(String level) {
    return switch (level) {
      case "WARN" -> "WARNING";
      case "TRACE" -> "DEBUG";
      default -> level;
    };
  }
}
