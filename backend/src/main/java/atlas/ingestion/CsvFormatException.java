package atlas.ingestion;

/** The quoting is broken, so it is no longer certain where any later row begins. */
final class CsvFormatException extends Exception {
  private static final long serialVersionUID = 1L;
  private final int line;

  CsvFormatException(int line, String message) {
    super(message);
    this.line = line;
  }

  int line() {
    return line;
  }
}
