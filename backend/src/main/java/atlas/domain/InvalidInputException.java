package atlas.domain;

/** The inputs break the contract, so no figures can be produced from them. */
public final class InvalidInputException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public InvalidInputException(String message) {
    super(message);
  }

  public static void require(boolean ok, String message) {
    if (!ok) {
      throw new InvalidInputException(message);
    }
  }

  /** Identifiers and provenance labels must carry visible text. */
  static String requireText(String value, String what) {
    require(value != null && !value.isBlank(), what + " is missing or blank");
    return value;
  }
}
