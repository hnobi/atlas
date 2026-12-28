package atlas.domain;

import java.util.regex.Pattern;

/** The inputs break the contract, so no figures can be produced from them. */
public final class InvalidInputException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /** Control, invisible formatting and unpaired surrogate characters, or a space at either end. */
  private static final Pattern DECEPTIVE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}]|^\\p{Z}|\\p{Z}$");

  public InvalidInputException(String message) {
    super(message);
  }

  public static void require(boolean ok, String message) {
    if (!ok) {
      throw new InvalidInputException(message);
    }
  }

  /** Labels must be visible text, so two that look the same are the same. */
  public static String requireText(String value, String what) {
    require(value != null && !value.isBlank(), what + " is missing or blank");
    require(!DECEPTIVE.matcher(value).find(), what + " has a surrounding space or a hidden character");
    return value;
  }
}
