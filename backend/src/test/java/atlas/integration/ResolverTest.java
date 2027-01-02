package atlas.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.domain.InvalidInputException;
import atlas.domain.Securities;
import atlas.domain.Securities.Version;
import atlas.domain.Security;
import atlas.domain.Security.AssetClass;
import atlas.domain.Security.Identifier;
import atlas.domain.Security.Listing;
import atlas.domain.Security.Name;
import atlas.domain.Security.Scheme;
import atlas.ingestion.SourceFile;
import atlas.integration.Reading.Context;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Names in an export lead to one instrument, or the row is rejected. */
class ResolverTest {
  private static final String ISIN = "US0378331005";
  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final LocalDate MONDAY = LocalDate.parse("2025-01-06");

  private static Identifier name(Scheme scheme, String value, String venue, String source, String from, String to) {
    return new Identifier(new Name(scheme, value, venue, source), LocalDate.parse(from), to == null ? null : LocalDate.parse(to));
  }

  /** Was OLD until Friday and is NEW from Monday. Another one is called OLD from Tuesday. */
  private static final Securities KNOWN = new Securities(List.of(
      new Version(7, 2, new Security("one", "One", AssetClass.EQUITY, "One plc", null,
          List.of(new Listing("XNAS", "USD", "USD", true), new Listing("XLON", "GBP", "GBX", false)), List.of(
              name(Scheme.ISIN, ISIN, null, null, "2000-01-01", null),
              name(Scheme.TICKER, "OLD", "XNAS", null, "2000-01-01", "2025-01-05"),
              name(Scheme.TICKER, "NEW", "XNAS", null, "2025-01-06", null),
              name(Scheme.TICKER, "ONE", "XLON", null, "2000-01-01", null),
              name(Scheme.SOURCE_CODE, "0017", null, "Somebody", "2000-01-01", null),
              name(Scheme.FIGI, "BBG000B9XRY4", "XNAS", null, "2000-01-01", null)))),
      new Version(9, 1, new Security("two", "Two", AssetClass.EQUITY, "Two plc", null,
          List.of(new Listing("XNAS", "USD", "USD", true)), List.of(
              name(Scheme.TICKER, "OLD", "XNAS", null, "2025-01-07", null))))));

  private static SourceFile file(String text) {
    return SourceFile.of(text.getBytes(StandardCharsets.UTF_8));
  }

  private static Mapping mapping(String role, String columns) {
    return Mapping.read(file("""
        {"mapping_id": "m", "version": "1", "source": "SOMEBODY", "role": "%s", "detect": ["Paper"],
         "format": {"delimiter": ",", "encoding": "UTF-8", "header_row": 1, "decimal": "."}, "columns": {%s}}"""
        .formatted(role, columns)));
  }

  private static Mapping positions(String rule) {
    return mapping("CONTROL_POSITIONS", "\"as_of\": {\"from\": \"Day\", \"pattern\": \"yyyy-MM-dd\"}, "
        + "\"units\": {\"constant\": \"1\"}, \"instrument_id\": " + rule);
  }

  private static Mapping activity() {
    return mapping("ACTIVITY", "\"occurred_at\": {\"from\": \"Day\", \"pattern\": \"yyyy-MM-dd'T'HH:mmXXX\"}, "
        + "\"event_id\": {\"from\": \"Day\"}, \"sequence\": {\"row_order\": \"AS_LISTED\"}, \"type\": {\"constant\": \"FEE\"}, "
        + "\"units\": {\"constant\": \"\"}, \"price\": {\"constant\": \"\"}, \"fee\": {\"constant\": \"\"}, \"amount\": {\"constant\": \"1\"}, "
        + "\"instrument_id\": {\"identifier\": \"TICKER\", \"from\": \"Paper\", \"venue\": {\"constant\": \"XNAS\"}}");
  }

  private static Mapping prices(String rule) {
    return mapping("PRICES", "\"session_date\": {\"from\": \"Day\", \"pattern\": \"yyyy-MM-dd\"}, \"observed_at\": {\"constant\": \"\"}, "
        + "\"available_at\": {\"constant\": \"\"}, \"currency\": {\"from\": \"Currency\"}, \"raw_close\": {\"constant\": \"1\"}, "
        + "\"source_id\": {\"constant\": \"x\"}, \"instrument_id\": " + rule);
  }

  private static Reading read(Mapping m, LocalDate session, String header, String row) {
    return Reading.of(m, file(header + "\n" + row + "\n"), new Context(KNOWN, session, NEW_YORK));
  }

  /** The ID, or why there is none. */
  private static String found(Reading r) {
    return r.rejected().isEmpty() ? r.rows().getFirst().results().getFirst().get("instrument_id")
        : r.rejected().getFirst().causes().getFirst().message();
  }

  @Test
  void everyKindOfNameLeadsToTheSameInstrument() {
    Reading isin = read(positions("{\"identifier\": \"ISIN\", \"from\": \"Paper\"}"), MONDAY, "Paper,Day", ISIN + ",2025-01-06");
    assertEquals("one", found(isin));
    assertEquals("one/2", isin.instruments().getFirst().label());
    assertEquals("one", found(read(positions("{\"identifier\": \"SOURCE_CODE\", \"from\": \"Paper\"}"), MONDAY, "Paper,Day", "0017,2025-01-06")));
    assertEquals("one", found(read(positions("{\"identifier\": \"FIGI\", \"from\": \"Paper\"}"), MONDAY, "Paper,Day", "BBG000B9XRY4,2025-01-06")));
    Mapping venue = positions("{\"identifier\": \"TICKER\", \"from\": \"Paper\", \"venue\": {\"from\": \"Place\", \"values\": {\"Nasdaq\": \"XNAS\", \"London\": \"XLON\", \"\": \"\"}}}");
    assertEquals("one", found(read(venue, MONDAY, "Paper,Day,Place", "NEW,2025-01-06,Nasdaq")));
    assertEquals("one", found(read(venue, MONDAY, "Paper,Day,Place", "ONE,2025-01-06,London")));
    assertEquals("No confirmed instrument had this name on 2025-01-06", found(read(venue, MONDAY, "Paper,Day,Place", "ONE,2025-01-06,Nasdaq")));
    assertEquals("The mapping does not say what this value means", found(read(venue, MONDAY, "Paper,Day,Place", "ONE,2025-01-06,Paris")));
    assertTrue(found(read(venue, MONDAY, "Paper,Day,Place", "ONE,2025-01-06,")).startsWith("A ticker needs its exchange"));
    assertEquals(List.of(), read(venue, MONDAY, "Paper,Day,Place", "NEW,2025-01-06,Nasdaq").unused());
  }

  @Test
  void aTickerCountsOnTheDateOfTheRow() {
    Mapping m = positions("{\"identifier\": \"TICKER\", \"from\": \"Paper\", \"venue\": {\"constant\": \"XNAS\"}}");
    assertEquals("one", found(read(m, MONDAY, "Paper,Day", "OLD,2025-01-03")));
    assertEquals("one", found(read(m, MONDAY, "Paper,Day", "NEW,2025-01-06")));
    assertEquals("two", found(read(m, MONDAY, "Paper,Day", "OLD,2025-01-07")));
    Reading gone = read(m, MONDAY, "Paper,Day", "OLD,2025-01-06");
    assertEquals("No confirmed instrument had this name on 2025-01-06", found(gone));
    assertEquals(List.of(new Reading.Unresolved(1, new Name(Scheme.TICKER, "OLD", "XNAS", null), MONDAY, false)), gone.unresolved());
    assertEquals(List.of(), gone.instruments());
    assertEquals("No confirmed instrument had this name on 2025-01-03", found(read(m, MONDAY, "Paper,Day", "NEW,2025-01-03")),
        "a position is not looked for on later days");
  }

  @Test
  void anEventMayHaveTheNameOfTheDayItWasExported() {
    assertEquals("one", found(read(activity(), MONDAY, "Paper,Day", "OLD,2025-01-03T17:00-05:00")));
    assertEquals("one", found(read(activity(), MONDAY, "Paper,Day", "NEW,2025-01-03T17:00-05:00")), "traded on Friday, renamed on Monday");
    assertEquals("No confirmed instrument had this name on 2025-01-03", found(read(activity(), null, "Paper,Day", "NEW,2025-01-03T17:00-05:00")));
    assertEquals("two", found(read(activity(), MONDAY.plusDays(2), "Paper,Day", "OLD,2025-01-06T10:00-05:00")), "between the two");
    assertEquals("one", found(read(activity(), MONDAY, "Paper,Day", "OLD,2025-01-06T01:00Z")), "still Sunday in New York");
    Reading both = read(activity(), LocalDate.parse("2025-02-03"), "Paper,Day", "OLD,2025-01-05T10:00-05:00");
    assertEquals("one", found(both), "the day itself decides first");
  }

  @Test
  void aNameOfSeveralInstrumentsIsForAPersonToDecide() {
    Securities twice = new Securities(List.of(
        new Version(1, 1, new Security("a", "A", AssetClass.ETF, "A", null, List.of(new Listing("XNAS", "USD", "USD", true)),
            List.of(name(Scheme.ISIN, ISIN, null, null, "2000-01-01", null)))),
        new Version(2, 1, new Security("b", "B", AssetClass.ETF, "B", null, List.of(new Listing("XNAS", "USD", "USD", true)),
            List.of(name(Scheme.ISIN, ISIN, null, null, "2000-01-01", null))))));
    Reading r = Reading.of(positions("{\"identifier\": \"ISIN\", \"from\": \"Paper\"}"), file("Paper,Day\n" + ISIN + ",2025-01-06\n"),
        new Context(twice, MONDAY, NEW_YORK));
    assertEquals("Several instruments had this name on 2025-01-06", found(r));
    assertTrue(r.unresolved().getFirst().several());
  }

  /** The file says what its number counts, which for a listing in pence may be pence or pounds. */
  @Test
  void aPriceOfAListingInPenceMayBeInPence() {
    Securities london = new Securities(List.of(new Version(3, 1, new Security("uk", "UK", AssetClass.EQUITY, "UK plc", null,
        List.of(new Listing("XLON", "GBP", "GBX", true)), List.of(name(Scheme.TICKER, "UKS", "XLON", null, "2000-01-01", null))))));
    for (String unit : List.of("GBX", "GBP", "USD")) {
      Reading r = Reading.of(prices("{\"identifier\": \"TICKER\", \"from\": \"Paper\", \"venue\": {\"from\": \"Place\"}}"),
          file("Paper,Day,Currency,Place\nUKS,2025-01-06," + unit + ",XLON\n"), new Context(london, MONDAY, NEW_YORK));
      assertEquals(unit.equals("USD") ? "This price is not in the currency of the listing" : "uk", found(r), unit);
    }
  }

  @Test
  void aPriceBelongsToThePrimaryListing() {
    String ticker = "{\"identifier\": \"TICKER\", \"from\": \"Paper\", \"venue\": {\"from\": \"Place\"}}";
    String header = "Paper,Day,Currency,Place";
    assertEquals("one", found(read(prices(ticker), MONDAY, header, "NEW,2025-01-06,USD,XNAS")));
    assertEquals("This price is not from the primary listing of the instrument", found(read(prices(ticker), MONDAY, header, "ONE,2025-01-06,GBP,XLON")));
    assertEquals("This price is not in the currency of the listing", found(read(prices(ticker), MONDAY, header, "NEW,2025-01-06,EUR,XNAS")));
    assertEquals("This price is not in the currency of the listing", found(read(prices(ticker), MONDAY, header, "NEW,2025-01-06,GBX,XNAS")));
    assertEquals("one", found(read(prices("{\"identifier\": \"FIGI\", \"from\": \"Paper\"}"), MONDAY, header, "BBG000B9XRY4,2025-01-06,USD,")));
    assertEquals("This name does not say at which exchange the price was formed",
        found(read(prices("{\"identifier\": \"SOURCE_CODE\", \"from\": \"Paper\"}"), MONDAY, header, "0017,2025-01-06,USD,")));
    assertTrue(assertThrows(InvalidInputException.class, () -> prices("{\"identifier\": \"ISIN\", \"from\": \"Paper\"}"))
        .getMessage().contains("cannot find a price by its ISIN"));
  }

  @Test
  void aRowOfAnInstrumentFileCountsWhileItIsValid() {
    Mapping m = mapping("INSTRUMENTS", "\"symbol\": {\"from\": \"Paper\"}, \"venue\": {\"constant\": \"XNAS\"}, \"currency\": {\"constant\": \"USD\"}, "
        + "\"price_unit\": {\"constant\": \"USD\"}, \"valid_from\": {\"from\": \"From\", \"pattern\": \"yyyy-MM-dd\"}, "
        + "\"valid_to\": {\"from\": \"To\", \"pattern\": \"yyyy-MM-dd\"}, "
        + "\"instrument_id\": {\"identifier\": \"TICKER\", \"from\": \"Paper\", \"venue\": {\"constant\": \"XNAS\"}}");
    assertEquals("one", found(read(m, MONDAY, "Paper,From,To", "OLD,2010-01-01,2025-01-05")));
    assertEquals("one", found(read(m, MONDAY, "Paper,From,To", "NEW,2025-01-06,")));
    assertEquals("one", found(read(m, LocalDate.parse("2025-01-03"), "Paper,From,To", "OLD,2010-01-01,2025-01-09")));
    assertEquals("two", found(read(m, null, "Paper,From,To", "OLD,2025-01-07,")));
  }

  @Test
  void anEmptyNameStaysEmptyAndABadDateIsNamed() {
    Mapping m = positions("{\"identifier\": \"ISIN\", \"from\": \"Paper\"}");
    assertEquals("", found(read(m, MONDAY, "Paper,Day", ",2025-01-06")));
    Reading r = read(m, MONDAY, "Paper,Day", ISIN + ",6 January");
    assertEquals(List.of("as_of", "instrument_id"), r.rejected().getFirst().causes().stream().map(Reading.Cause::column).toList());
    assertEquals(List.of(), r.unresolved());
    assertTrue(found(read(m, MONDAY, "Paper,Day", "US0378331050,2025-01-06")).startsWith("This is not an ISIN"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "{\"identifier\": \"CUSIP\", \"from\": \"Paper\"}",
      "{\"identifier\": \"TICKER\", \"from\": \"Paper\"}",
      "{\"identifier\": \"ISIN\", \"from\": \"Paper\", \"venue\": {\"constant\": \"XNAS\"}}",
      "{\"identifier\": \"TICKER\", \"from\": \"Paper\", \"venue\": {\"constant\": \"\"}}",
      "{\"identifier\": \"ISIN\", \"from\": \"Paper\", \"values\": {\"a\": \"b\"}}",
      "{\"identifier\": \"ISIN\"}"})
  void aRuleThatCannotWorkIsRefused(String rule) {
    assertThrows(InvalidInputException.class, () -> positions(rule));
  }
}
