package atlas.application;

import atlas.domain.CloseResult;
import atlas.domain.DataStatus;

/** How far a session's data can be relied on, from best to worst. */
public enum Outcome {
  READY("READY_FOR_REVIEW"),
  BLOCKED("BLOCKED"),
  INVALID("INVALID");

  private final String status;

  Outcome(String status) {
    this.status = status;
  }

  /** The name used in reports. */
  public String status() {
    return status;
  }

  static Outcome of(CloseResult result) {
    return result.dataStatus() == DataStatus.BLOCKED ? BLOCKED : READY;
  }
}
