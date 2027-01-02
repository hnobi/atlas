package atlas.domain;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/** One ledger entry. The type is sealed, so every switch over it must handle each kind. */
public sealed interface Event {
  String id();

  /** The cash balance that it changes. Constructors without one mean dollars, which is all that methods 1 and 2 know. */
  Currency currency();

  /** External money in (positive) or out (negative). A contribution, never profit. */
  record Flow(String id, Currency currency, BigDecimal amount) implements Event {
    public Flow(String id, BigDecimal amount) {
      this(id, Currency.USD, amount);
    }

    public Flow {
      requireText(id, "Event id");
    }
  }

  /** A fill. Positive units buy, negative units sell. */
  record Trade(String id, Currency currency, String instrumentId, BigDecimal units, BigDecimal price, BigDecimal fee)
      implements Event {
    public Trade(String id, String instrumentId, BigDecimal units, BigDecimal price, BigDecimal fee) {
      this(id, Currency.USD, instrumentId, units, price, fee);
    }

    public Trade {
      requireText(id, "Event id");
      requireText(instrumentId, "Instrument id of trade " + id);
      require(units.signum() != 0, "Trade " + id + " has zero units");
      require(price.signum() > 0, "Trade " + id + " has a nonpositive price");
      require(fee.signum() >= 0, "Trade " + id + " has a negative fee");
    }
  }

  /** A net cash dividend already booked to cash. */
  record Income(String id, Currency currency, String instrumentId, BigDecimal amount) implements Event {
    public Income(String id, String instrumentId, BigDecimal amount) {
      this(id, Currency.USD, instrumentId, amount);
    }

    public Income {
      requireText(id, "Event id");
      requireText(instrumentId, "Instrument id of income " + id);
      require(amount.signum() > 0, "Income " + id + " must be positive");
    }
  }

  /**
   * A fee, tax or interest that belongs to no trade. The amount is what it does to cash: a charge is negative,
   * a refund or a credit positive. Interest is earned on cash, so only the others may name an instrument.
   */
  record CashEntry(Kind kind, String id, Currency currency, @Nullable String instrumentId, BigDecimal amount)
      implements Event {
    public enum Kind { FEE, TAX, INTEREST }

    public CashEntry(Kind kind, String id, @Nullable String instrumentId, BigDecimal amount) {
      this(kind, id, Currency.USD, instrumentId, amount);
    }

    public CashEntry {
      requireText(id, "Event id");
      require(amount.signum() != 0, kind + " " + id + " must not be zero");
      if (instrumentId != null) {
        requireText(instrumentId, "Instrument id of " + kind + " " + id);
        require(kind != Kind.INTEREST, "Interest " + id + " must not name an instrument");
      }
    }
  }

  /**
   * One side of a conversion: what it does to the cash of one currency, apart from the fee. The other side is a second
   * event with the same ID. No rate is kept, because the two amounts are what happened.
   */
  record Exchange(String id, Currency currency, BigDecimal amount, BigDecimal fee) implements Event {
    public Exchange {
      requireText(id, "Event id");
      require(amount.signum() != 0, "Conversion " + id + " must not be zero");
      require(fee.signum() >= 0, "Conversion " + id + " has a negative fee");
    }
  }
}
