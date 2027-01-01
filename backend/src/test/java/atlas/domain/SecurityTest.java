package atlas.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.domain.Security.AssetClass;
import atlas.domain.Security.Identifier;
import atlas.domain.Security.Listing;
import atlas.domain.Security.Name;
import atlas.domain.Security.Scheme;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What an instrument may say, and how it is found by its names on a date. */
class SecurityTest {
  private static final Listing NASDAQ = new Listing("XNAS", "USD", "USD", true);

  private static LocalDate day(String d) {
    return LocalDate.parse(d);
  }

  private static Identifier isin(String value) {
    return new Identifier(new Name(Scheme.ISIN, value, null, null), day("2020-01-01"), null);
  }

  private static Identifier ticker(String value, String from, String to) {
    return new Identifier(new Name(Scheme.TICKER, value, "XNAS", null), day(from), to == null ? null : day(to));
  }

  private static Security security(String id, Identifier... identifiers) {
    return new Security(id, "Example", AssetClass.EQUITY, "Example plc", "US", List.of(NASDAQ), List.of(identifiers));
  }

  private static void refused(String part, Executable made) {
    String message = assertThrows(InvalidInputException.class, made).getMessage();
    assertTrue(message.contains(part), message);
  }

  @ParameterizedTest
  @ValueSource(strings = {"US0378331005", "GB0002634946", "DE0007164600", "US5949181045"})
  void aRealIsinHasTheRightCheckDigit(String isin) {
    assertTrue(Security.isIsin(isin));
    int last = isin.charAt(11) - '0';
    assertFalse(Security.isIsin(isin.substring(0, 11) + (last + 1) % 10));
  }

  @ParameterizedTest
  @ValueSource(strings = {"US0378331050", "us0378331005", "US037833100", "0378331005US", "US03783310O5", ""})
  void anythingElseIsNoIsin(String text) {
    assertFalse(Security.isIsin(text));
  }

  @Test
  void aNameNeedsWhatMakesItUnique() {
    refused("needs its exchange", () -> new Name(Scheme.TICKER, "AAPL", null, null));
    refused("not where it trades", () -> new Name(Scheme.ISIN, "US0378331005", "XNAS", null));
    refused("needs its source", () -> new Name(Scheme.SOURCE_CODE, "17", null, null));
    refused("needs its source", () -> new Name(Scheme.TICKER, "AAPL", "XNAS", "Somebody"));
    refused("FIGI", () -> new Name(Scheme.FIGI, "BBG", null, null));
    refused("surrounding space", () -> new Name(Scheme.TICKER, "AAPL ", "XNAS", null));
    refused("before it starts", () -> ticker("AAPL", "2025-01-02", "2025-01-01"));
  }

  @Test
  void anInstrumentMakesSense() {
    Identifier isin = isin("US0378331005");
    refused("there twice", () -> security("a", ticker("X", "2020-01-01", "2024-12-31"), ticker("X", "2024-12-31", null)));
    assertNotNull(security("a", ticker("X", "2020-01-01", "2024-12-31"), ticker("X", "2025-01-01", null)));
    refused("from 1 to", () -> security("a"));
    refused("ISIN of something else", () -> security("US5949181045", isin));
    assertNotNull(security("US0378331005", isin));
    refused("letters, digits", () -> security("a/1", isin));
    refused("no listing", () -> security("a", new Identifier(new Name(Scheme.TICKER, "X", "XLON", null), day("2020-01-01"), null)));
    for (List<Listing> wrong : List.of(List.<Listing>of(), List.of(new Listing("XNAS", "USD", "USD", false)),
        List.of(NASDAQ, new Listing("XLON", "GBP", "GBX", true)), List.of(NASDAQ, new Listing("XNAS", "USD", "USD", false)))) {
      assertThrows(InvalidInputException.class,
          () -> new Security("a", "Example", AssetClass.ETF, "Example", null, wrong, List.of(isin)));
    }
    refused("pounds", () -> new Listing("XNAS", "USD", "GBX", true));
    refused("market code", () -> new Listing("Nasdaq", "USD", "USD", true));
  }

  @Test
  void twoInstrumentsShareANameOnlyAtDifferentTimes() {
    Security old = security("old", ticker("X", "2010-01-01", "2024-12-31"));
    assertNull(old.sharedWith(security("new", ticker("X", "2025-01-01", null))));
    assertEquals("TICKER X at XNAS", old.sharedWith(security("new", ticker("X", "2024-12-31", null))).label());
    Name mine = new Name(Scheme.SOURCE_CODE, "17", null, "Broker");
    Name theirs = new Name(Scheme.SOURCE_CODE, "17", null, "Custodian");
    Name again = new Name(Scheme.SOURCE_CODE, "17", "XNAS", "BROKER");
    assertNull(security("a", new Identifier(mine, day("2020-01-01"), null))
        .sharedWith(security("b", new Identifier(theirs, day("2020-01-01"), null))));
    assertNotNull(security("a", new Identifier(mine, day("2020-01-01"), null))
        .sharedWith(security("b", new Identifier(again, day("2020-01-01"), null))));
  }

  @Test
  void aNameIsFoundOnTheDaysItWasUsed() {
    Securities all = new Securities(List.of(
        new Securities.Version(1, 1, security("old", ticker("X", "2010-01-01", "2024-12-31"))),
        new Securities.Version(2, 4, security("new", ticker("X", "2025-01-02", null), ticker("Y", "2010-01-01", "2025-01-01")))));
    Name x = new Name(Scheme.TICKER, "X", "XNAS", null);
    assertEquals("old/1", all.find(x, day("2024-12-31"), day("2024-12-31")).getFirst().version().label());
    assertEquals(List.of(), all.find(x, day("2025-01-01"), day("2025-01-01")));
    assertEquals("new/4", all.find(x, day("2025-01-02"), day("2025-01-02")).getFirst().version().label());
    assertEquals(2, all.find(x, day("2024-12-31"), day("2025-01-02")).size());
    assertEquals(1, all.find(new Name(Scheme.TICKER, "Y", "XNAS", null), day("2024-12-31"), day("2025-01-01")).size());
    assertEquals(List.of(), all.find(new Name(Scheme.TICKER, "X", "XNYS", null), day("2024-12-31"), day("2024-12-31")));
  }
}
