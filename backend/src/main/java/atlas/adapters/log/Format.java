package atlas.adapters.log;

import ch.qos.logback.core.PropertyDefinerBase;

/** Chooses the format before the first line is written, for every command and not only for the server. */
public final class Format extends PropertyDefinerBase {
  @Override
  public String getPropertyValue() {
    return "local".equals(System.getenv().getOrDefault("ATLAS_ENVIRONMENT", "local")) ? "text" : "json";
  }
}
