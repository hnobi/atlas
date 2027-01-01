package atlas.application;

import atlas.ingestion.Problem;
import java.util.List;

/** A request that was understood and refused. The code is stable, so clients may depend on it. */
public final class RefusedException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public enum Kind { NOT_FOUND, FORBIDDEN, CONFLICT, REJECTED, STALE, TOO_MANY }

  private final Kind kind;
  private final String code;
  private final transient List<Problem> problems;

  RefusedException(Kind kind, String code, String message, List<Problem> problems) {
    super(message);
    this.kind = kind;
    this.code = code;
    this.problems = List.copyOf(problems);
  }

  RefusedException(Kind kind, String code, String message) {
    this(kind, code, message, List.of());
  }

  public Kind kind() {
    return kind;
  }

  public String code() {
    return code;
  }

  public List<Problem> problems() {
    return problems;
  }
}
