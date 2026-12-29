package atlas.ingestion;

/** A valid event that belongs to another day. Listed so that nothing is left out silently. */
public record ExcludedEvent(String file, BatchRow row, Reason reason) {
  public enum Reason { AT_OR_BEFORE_OPENING_CLOSE, AFTER_CLOSING_CLOSE }
}
