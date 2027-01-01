package atlas.integration;

import static atlas.domain.InvalidInputException.require;

import atlas.domain.EcbDays;
import atlas.domain.InvalidInputException;
import atlas.ingestion.CsvReader;
import atlas.ingestion.CsvRecord;
import atlas.ingestion.SourceFile;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Reads what the European Central Bank answers about its euro reference rates. Everything that decides what a figure
 * means has to be as it was in the recorded answers. Otherwise the whole answer is refused, and nothing is guessed.
 */
public final class EcbAnswer {
  /** One euro in the quote currency. Row is the position in the answer, without its header. */
  public record Rate(int row, LocalDate day, String quote, BigDecimal rate, @Nullable Instant observedAt) {}

  private static final int MOST_ROWS = 50_000;
  private static final Map<String, String> EXPECTED = Map.of("FREQ", "D", "CURRENCY_DENOM", "EUR", "EXR_TYPE", "SP00",
      "EXR_SUFFIX", "A", "OBS_STATUS", "A", "UNIT_MULT", "0");
  private static final String TIME = "2.15 pm (C.E.T.)";

  private EcbAnswer() {}

  /** An answer without a single byte means that there is no rate for any of these days. */
  public static List<Rate> read(SourceFile answer, List<String> currencies, LocalDate from, LocalDate to) {
    if (answer.content().length == 0) {
      return List.of();
    }
    List<CsvRecord> records = CsvReader.read(answer, StandardCharsets.UTF_8, ',', MOST_ROWS + 2);
    require(records.size() <= MOST_ROWS + 1, "The answer has more than " + MOST_ROWS + " rows");
    List<String> header = records.getFirst().fields();
    List<Rate> rates = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (int row = 1; row < records.size(); row++) {
      List<String> fields = records.get(row).fields();
      String where = "Row " + row + " of the answer";
      require(fields.size() == header.size(), where + " has another number of columns than the header");
      EXPECTED.forEach((name, value) ->
          require(value(header, fields, name).equals(value), where + " has an unexpected " + name));
      String quote = value(header, fields, "CURRENCY");
      require(currencies.contains(quote) && quote.equals(value(header, fields, "UNIT")),
          where + " is for another currency");
      LocalDate day = day(value(header, fields, "TIME_PERIOD"), where);
      require(!day.isBefore(from) && !day.isAfter(to), where + " is for a day that was not asked for");
      require(seen.add(quote + day), where + " repeats a rate");
      String rate = value(header, fields, "OBS_VALUE");
      require(rate.matches("[0-9]{1,9}(\\.[0-9]{1,10})?") && new BigDecimal(rate).signum() > 0,
          where + " has no usable rate");
      rates.add(new Rate(row, day, quote, new BigDecimal(rate),
          value(header, fields, "TITLE_COMPL").endsWith(TIME)
              ? day.atTime(LocalTime.of(14, 15)).atZone(EcbDays.ZONE).toInstant() : null));
    }
    return rates;
  }

  private static String value(List<String> header, List<String> fields, String name) {
    int at = header.indexOf(name);
    require(at >= 0 && at == header.lastIndexOf(name), "The answer needs exactly one column " + name);
    return fields.get(at);
  }

  private static LocalDate day(String text, String where) {
    try {
      return LocalDate.parse(text);
    } catch (DateTimeParseException e) {
      throw new InvalidInputException(where + " has no usable day");
    }
  }
}
