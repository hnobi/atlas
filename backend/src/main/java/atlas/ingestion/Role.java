package atlas.ingestion;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** The canonical file roles and columns in docs/02-data.md section 8, and the sessions each must cover. */
public enum Role {
  INSTRUMENTS(Sessions.CLOSING, "instrument_id", "symbol", "venue", "currency", "price_unit", "valid_from",
      "valid_to"),
  OPENING_POSITIONS(Sessions.OPENING, "as_of", "instrument_id", "units"),
  OPENING_CASH(Sessions.OPENING, "as_of", "currency", "amount", "basis"),
  ACTIVITY(Sessions.CLOSING, "event_id", "occurred_at", "sequence", "type", "instrument_id", "units", "price",
      "fee", "amount"),
  CONTROL_POSITIONS(Sessions.CLOSING, "as_of", "instrument_id", "units"),
  CONTROL_CASH(Sessions.CLOSING, "as_of", "currency", "amount", "basis"),
  PRICES(Sessions.BOTH, "instrument_id", "session_date", "observed_at", "available_at", "currency", "raw_close",
      "source_id"),
  FX(Sessions.BOTH, "session_date", "observed_at", "available_at", "base_ccy", "quote_ccy", "rate", "source_id"),
  ACTIONS(Sessions.CLOSING, "session_date", "instrument_id", "action_type", "source_id"),
  EXTERNAL_VALUATION(Sessions.CLOSING, "session_date", "book_value_gbp", "net_flow_gbp", "pnl_gbp", "policy_id",
      "source_id");

  enum Sessions { OPENING, CLOSING, BOTH }

  private final Sessions sessions;
  private final List<String> columns;

  Role(Sessions sessions, String... columns) {
    this.sessions = sessions;
    this.columns = List.of(columns);
  }

  public List<String> columns() {
    return columns;
  }

  /** Only together, and only from method 3. Activity without them is in dollars and converts nothing. */
  public List<String> extraColumns() {
    return this == ACTIVITY ? List.of("currency", "other_currency", "other_amount") : List.of();
  }

  /** Both, for a file that has more than the columns it must have. */
  public List<String> allColumns() {
    return Stream.concat(columns.stream(), extraColumns().stream()).toList();
  }

  /** The columns of a file with this header in their usual order, or null if it is no file of this role. */
  @Nullable List<String> form(List<String> header) {
    return Stream.of(columns, allColumns())
        .filter(c -> c.size() == header.size() && Set.copyOf(c).equals(Set.copyOf(header))).findFirst().orElse(null);
  }

  boolean coversOpening() {
    return sessions != Sessions.CLOSING;
  }

  boolean coversClosing() {
    return sessions != Sessions.OPENING;
  }

  /** Checks the ledger, so it may not come from the same system. */
  boolean isControl() {
    return this == CONTROL_POSITIONS || this == CONTROL_CASH || this == EXTERNAL_VALUATION;
  }

  /** Says what was true at a session's close or during the session, so it cannot be written before that close. */
  boolean statesASession() {
    return isLedger() || isControl() || this == ACTIONS;
  }

  boolean isMarket() {
    return this == PRICES || this == FX;
  }

  boolean isLedger() {
    return this == OPENING_POSITIONS || this == OPENING_CASH || this == ACTIVITY;
  }
}
