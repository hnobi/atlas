package atlas.ingestion;

import static atlas.domain.InvalidInputException.requireText;

import atlas.domain.InvalidInputException;
import atlas.ingestion.Problem.Code;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.function.BiFunction;

/** Reads typed cells from one row. A bad cell is recorded and returned as null, so checking continues. */
final class RowReader {
  private final String file;
  private final BatchRow row;
  private final List<Problem> problems;

  RowReader(String file, BatchRow row, List<Problem> problems) {
    this.file = file;
    this.row = row;
    this.problems = problems;
  }

  String file() {
    return file;
  }

  BatchRow row() {
    return row;
  }

  void report(Code code, String column, String message) {
    problems.add(new Problem(code, file, row.number(), row.line(), column, message));
  }

  boolean isEmpty(String column) {
    return row.values().get(column).isEmpty();
  }

  String text(String column) {
    return parse(column, (value, what) -> requireText(value, what));
  }

  BigDecimal decimal(String column) {
    return parse(column, Formats::decimal);
  }

  BigDecimal positive(String column) {
    return signed(column, 1, "must be above zero");
  }

  BigDecimal nonnegative(String column) {
    return signed(column, 0, "must not be negative");
  }

  LocalDate date(String column) {
    return parse(column, Formats::date);
  }

  Instant instant(String column) {
    return parse(column, Formats::instant);
  }

  /** True if the cell holds exactly the one supported value. */
  boolean expect(String column, String supported) {
    boolean ok = row.values().get(column).equals(supported);
    if (!ok) {
      report(Code.UNSUPPORTED_VALUE, column, "Only " + supported + " is supported");
    }
    return ok;
  }

  void expectEmpty(String... columns) {
    for (String column : columns) {
      if (!isEmpty(column)) {
        report(Code.UNEXPECTED_VALUE, column, "Must be empty for this event type");
      }
    }
  }

  private BigDecimal signed(String column, int lowestSign, String rule) {
    BigDecimal value = decimal(column);
    if (value != null && value.signum() < lowestSign) {
      report(Code.INVALID_VALUE, column, column + " " + rule);
      return null;
    }
    return value;
  }

  private <T> T parse(String column, BiFunction<String, String, T> format) {
    try {
      return format.apply(row.values().get(column), column);
    } catch (InvalidInputException e) {
      report(Code.INVALID_VALUE, column, e.getMessage());
      return null;
    }
  }
}
