package atlas.ingestion;

/**
 * One reason the set was refused. Rows count from 1 after the header. Anything not tied to a file, row or
 * column leaves it null.
 */
public record Problem(Code code, String file, Integer row, Integer line, String column, String message) {
  public enum Code {
    // The set
    MISSING_BATCH, DUPLICATE_BATCH, MISSING_PRICE, MISSING_FX, MISSING_CASH,
    // One file and its provenance
    UNREADABLE_FILE, CHECKSUM_MISMATCH, ROW_COUNT_MISMATCH, INVALID_CSV, INVALID_HEADER, UNSUPPORTED_MAPPING,
    INCOMPLETE_COVERAGE, WRONG_BOOK, NOT_INDEPENDENT,
    // One row
    WRONG_FIELD_COUNT, INVALID_VALUE, UNSUPPORTED_VALUE, UNEXPECTED_VALUE, DUPLICATE, WRONG_SESSION,
    BASIS_MISMATCH, UNKNOWN_INSTRUMENT, AMBIGUOUS_INSTRUMENT, AMBIGUOUS_ORDER, FUTURE_EVENT, STALE_OBSERVATION,
    FUTURE_OBSERVATION, AFTER_CUTOFF, UNSUPPORTED_ACTION, UNMATCHED_DIVIDEND, UNMATCHED_INCOME
  }
}
