package atlas.domain;

import static atlas.domain.InvalidInputException.require;

import java.math.BigDecimal;

/** The mandate: single-name limit as a fraction of book value, and the scenario to run. */
public record Policy(BigDecimal maxWeight, Shocks shocks) {
  public Policy {
    require(maxWeight.signum() > 0 && maxWeight.compareTo(BigDecimal.ONE) <= 0,
        "Maximum weight must be above 0 and at most 1");
  }
}
