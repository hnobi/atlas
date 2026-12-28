package atlas.domain;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import java.math.BigDecimal;

/** One ledger entry. The type is sealed, so every switch over it must handle each kind. */
public sealed interface Event {
  String id();

  /** External money in (positive) or out (negative). A contribution, never profit. */
  record Flow(String id, BigDecimal amount) implements Event {
    public Flow {
      requireText(id, "Event id");
    }
  }

  /** A fill. Positive units buy, negative units sell. */
  record Trade(String id, String instrumentId, BigDecimal units, BigDecimal price, BigDecimal fee)
      implements Event {
    public Trade {
      requireText(id, "Event id");
      requireText(instrumentId, "Instrument id of trade " + id);
      require(units.signum() != 0, "Trade " + id + " has zero units");
      require(price.signum() > 0, "Trade " + id + " has a nonpositive price");
      require(fee.signum() >= 0, "Trade " + id + " has a negative fee");
    }
  }

  /** A net cash dividend already booked to cash. */
  record Income(String id, String instrumentId, BigDecimal amount) implements Event {
    public Income {
      requireText(id, "Event id");
      requireText(instrumentId, "Instrument id of income " + id);
      require(amount.signum() > 0, "Income " + id + " must be positive");
    }
  }
}
