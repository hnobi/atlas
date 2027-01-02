package atlas.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The calculation for several currencies. The examples are those of docs/spec/18-fx-policy.md. */
class CurrencyValuationTest {
  private static final LocalDate OPENING = LocalDate.parse("2025-01-02");
  private static final LocalDate CLOSING = LocalDate.parse("2025-01-03");

  static Stream<JsonNode> cases() throws IOException {
    try (InputStream in = CurrencyValuationTest.class.getResourceAsStream("/several-currencies.json")) {
      List<JsonNode> cases = new ArrayList<>();
      new ObjectMapper().readTree(in).forEach(cases::add);
      assertEquals(250, cases.size());
      return cases.stream();
    }
  }

  /** The answers were worked out by model-validation/currencies.py, which shares no code with Atlas. */
  @ParameterizedTest
  @MethodSource("cases")
  void agreesWithTheSecondImplementation(JsonNode c) {
    List<CurrencyBook> books = new ArrayList<>();
    c.get("book").properties().forEach(part -> books.add(book(part.getKey(), part.getValue())));
    FxRates opening = rates(c, OPENING, 0);
    FxRates closing = rates(c, CLOSING, 1);
    if (c.has("refused")) {
      String[] missing = c.get("refused").asText().split(" ");
      String reason = assertThrows(InvalidInputException.class,
          () -> CurrencyValuation.calculate(books, opening, closing)).getMessage();
      assertTrue(reason.startsWith("No " + missing[0] + " rate for " + (missing[1].equals("opening") ? OPENING : CLOSING)),
          reason + ", expected " + c.get("refused"));
      return;
    }
    CurrencyValuation v = CurrencyValuation.calculate(books, opening, closing);
    JsonNode want = c.get("result");
    BaseFigures f = v.figures();
    Attribution a = f.attribution();
    Map<String, BigDecimal> got = Map.ofEntries(Map.entry("opening", f.opening()), Map.entry("closing", f.closing()),
        Map.entry("flow", f.flow()), Map.entry("pnl", a.economicPnl()), Map.entry("market", a.market()),
        Map.entry("execution", a.execution()), Map.entry("income", a.income()), Map.entry("fees", a.fees()),
        Map.entry("interest", a.interest()), Map.entry("taxes", a.taxes()), Map.entry("currency", a.currency()),
        Map.entry("conversion", a.conversion()));
    assertEquals(want.size(), got.size());
    got.forEach((name, amount) -> assertNumber(want.get(name).asText(), amount, name));
    assertNumber("0", a.residual(), "residual");
    assertEquals(c.get("effects").size(), v.effects().size());
    v.effects().forEach(e -> assertNumber(c.get("effects").get(e.opening().currency().code()).asText(),
        e.effect().amount(), "effect of " + e.opening().currency()));
    assertEquals(c.get("holdings").size(), v.translatedHoldings().size());
    v.translatedHoldings().forEach(h -> {
      assertNumber(c.get("holdings").get(h.instrumentId()).get(0).asText(), h.baseValue(), "value of " + h.instrumentId());
      assertNumber(c.get("holdings").get(h.instrumentId()).get(1).asText(), h.baseContribution(), h.instrumentId());
    });
  }

  private static CurrencyBook book(String currency, JsonNode part) {
    List<Instrument> instruments = new ArrayList<>();
    part.get("holdings").forEach(
        h -> instruments.add(new Instrument(h.get(0).asText(), new Currency(currency), d(h.get(1)), d(h.get(2)), d(h.get(3)))));
    Currency c = new Currency(currency);
    List<Event> events = new ArrayList<>();
    for (JsonNode e : part.get("events")) {
      String id = "e" + events.size();
      String type = e.get(0).asText();
      events.add(switch (type) {
        case "FLOW" -> new Event.Flow(id, c, d(e.get(1)));
        case "TRADE" -> new Event.Trade(id, c, e.get(1).asText(), d(e.get(2)), d(e.get(3)), d(e.get(4)));
        case "INCOME" -> new Event.Income(id, c, e.get(1).asText(), d(e.get(2)));
        case "EXCHANGE" -> new Event.Exchange(id, c, d(e.get(1)), d(e.get(2)));
        default -> new Event.CashEntry(Event.CashEntry.Kind.valueOf(type), id, c, null, d(e.get(1)));
      });
    }
    return new CurrencyBook(new Currency(currency), d(part.get("cash")), instruments, events);
  }

  private static FxRates rates(JsonNode c, LocalDate session, int close) {
    Map<String, BigDecimal> rates = new HashMap<>();
    c.get("rates").get(close).properties().forEach(r -> rates.put(r.getKey(), d(r.getValue())));
    return new FxRates(session, new Currency(c.get("base").asText()), new Currency(c.get("quote_base").asText()), rates);
  }

  // --- Worked examples ---

  @Test
  void threeCurrenciesInOneBook() {
    List<CurrencyBook> cash = List.of(cash("GBP", "5000"), cash("USD", "10000"), cash("EUR", "1000"));
    CurrencyValuation v = CurrencyValuation.calculate(cash, ecb(Currency.GBP, OPENING, "1.0321", "0.83118"),
        ecb(Currency.GBP, CLOSING, "1.0299", "0.82993"));
    assertRounded("13884.4694", v.figures().opening());
    assertRounded("13888.2852", v.figures().closing());
    assertRounded("3.8158", v.figures().attribution().currency());
    // One rises and the other falls, which the sum hides. The base currency has no line.
    assertEquals(List.of("USD", "EUR"), v.effects().stream().map(e -> e.opening().currency().code()).toList());
    assertRounded("5.0658", v.effects().get(0).effect().amount());
    assertRounded("-1.2500", v.effects().get(1).effect().amount());

    BaseFigures inEuro = CurrencyValuation.calculate(cash, ecb(Currency.EUR, OPENING, "1.0321", "0.83118"),
        ecb(Currency.EUR, CLOSING, "1.0299", "0.82993")).figures();
    assertEquals(Currency.EUR, inEuro.currency());
    assertRounded("16704.5278", inEuro.opening());
    assertRounded("16734.2850", inEuro.closing());
    assertRounded("29.7572", inEuro.attribution().currency());
  }

  @Test
  void aCarriedRateMovesNothingUntilTheNextFixing() {
    FxRates thursday = ecb(Currency.GBP, OPENING, "1.1000", "0.8500");
    FxRates tuesday = ecb(Currency.GBP, CLOSING, "1.1200", "0.8550");
    BaseFigures monday = CurrencyValuation.calculate(List.of(shares("200", "202")), thursday, thursday).figures();
    assertRounded("23181.8182", monday.opening());
    assertRounded("23336.3636", monday.closing());
    assertRounded("154.5455", monday.attribution().market());
    assertNumber("0", monday.attribution().currency(), "currency");
    BaseFigures after = CurrencyValuation.calculate(List.of(shares("202", "202")), thursday, tuesday).figures();
    assertNumber(monday.closing().toPlainString(), after.opening(), "opens where it closed");
    assertRounded("23054.4643", after.closing());
    assertRounded("-281.8994", after.attribution().currency());
    assertRounded("-281.8994", after.attribution().economicPnl());
  }

  @Test
  void aNewSourceStillOpensAtTheOldClose() {
    Attribution a = CurrencyValuation.calculate(List.of(cash("USD", "100000")), perDollar(OPENING, "0.8000"),
        perDollar(CLOSING, "0.8050")).figures().attribution();
    assertNumber("500", a.currency(), "currency");
    assertNumber("500", a.economicPnl(), "P&L");
  }

  /** £1,000, and a deposit of €100. There is no rate for the euro at the opening, and none is needed. */
  @Test
  void aCurrencyCanArriveDuringTheSession() {
    List<CurrencyBook> books = List.of(cash("GBP", "1000"),
        new CurrencyBook(Currency.EUR, BigDecimal.ZERO, List.of(), List.of(new Event.Flow("in", Currency.EUR, d("100")))));
    FxRates none = new FxRates(OPENING, Currency.GBP, Currency.USD, Map.of());
    CurrencyValuation v = CurrencyValuation.calculate(books, none, ecb(Currency.GBP, CLOSING, "1.0299", "0.82993"));
    assertNumber("1082.993", v.figures().closing(), "closing");
    assertNumber("82.993", v.figures().flow(), "flow");
    assertNumber("0", v.figures().attribution().economicPnl(), "P&L");
    assertEquals(List.of(), v.effects());
    assertEquals("No GBP rate for 2025-01-03, and the book has an amount that needs it",
        assertThrows(InvalidInputException.class, () -> CurrencyValuation.calculate(books, none,
            new FxRates(CLOSING, Currency.GBP, Currency.USD, Map.of()))).getMessage());
  }

  @Test
  void cashInOneCurrencyDoesNotCoverAnother() {
    List<CurrencyBook> books = List.of(cash("GBP", "1000000"), new CurrencyBook(Currency.USD, d("10"), List.of(),
        List.of(new Event.Flow("out", d("-11")))));
    FxRates rates = ecb(Currency.GBP, OPENING, "1.1", "0.85");
    assertEquals("Event out leaves cash negative", assertThrows(InvalidInputException.class,
        () -> CurrencyValuation.calculate(books, rates, rates)).getMessage());
  }

  @Test
  void partsOfABookMustNotOverlap() {
    FxRates rates = ecb(Currency.GBP, OPENING, "1.1", "0.85");
    assertThrows(InvalidInputException.class,
        () -> CurrencyValuation.calculate(List.of(cash("USD", "1"), cash("USD", "2")), rates, rates));
    CurrencyBook inPounds = new CurrencyBook(Currency.GBP, d("1"),
        List.of(new Instrument("A", Currency.GBP, d("1"), d("1"), d("1"))), List.of());
    assertThrows(InvalidInputException.class,
        () -> CurrencyValuation.calculate(List.of(shares("1", "1"), inPounds), rates, rates));
    assertThrows(InvalidInputException.class, () -> CurrencyValuation.calculate(List.of(cash("USD", "1")), rates,
        ecb(Currency.EUR, CLOSING, "1.1", "0.85")), "the base currency changed");
    assertThrows(InvalidInputException.class, () -> CurrencyValuation.calculate(List.of(cash("USD", "0")), rates, rates));
  }

  // --- Types ---

  @Test
  void twoCurrenciesCannotBeAdded() {
    Money pounds = new Money(d("1"), Currency.GBP);
    assertEquals(new Money(d("3"), Currency.GBP), pounds.plus(new Money(d("2"), Currency.GBP)));
    assertEquals("Cannot add USD to GBP", assertThrows(InvalidInputException.class,
        () -> pounds.plus(new Money(d("2"), Currency.USD))).getMessage());
  }

  @Test
  void penceIsAUnitAndNoCurrency() {
    Money pence = new Quote(d("250"), QuotationUnit.GBX).toPrice();
    Money pounds = new Quote(d("2.50"), QuotationUnit.of(Currency.GBP)).toPrice();
    assertEquals(Currency.GBP, pence.currency());
    assertNumber(pounds.amount().toPlainString(), pence.amount(), "250p is £2.50");
    for (String code : List.of("GBX", "GBp", "gbp", "", "XXX")) {
      assertThrows(InvalidInputException.class, () -> new Currency(code), code);
    }
    assertNumber("0.01", Currency.GBP.minorUnit(), "penny");
  }

  @Test
  void theOldRatesGiveTheSameCrosses() {
    FxFix fix = new FxFix(d("1.0299"), d("0.82993"));
    FxRates rates = ecb(Currency.GBP, CLOSING, "1.0299", "0.82993");
    for (Currency c : List.of(Currency.USD, Currency.GBP, Currency.EUR)) {
      assertNumber(rates.toBase(c).toPlainString(), fix.toBase(c), c.code());
    }
    assertEquals(Currency.GBP, fix.base());
  }

  private static CurrencyBook cash(String currency, String amount) {
    return new CurrencyBook(new Currency(currency), d(amount), List.of(), List.of());
  }

  private static CurrencyBook shares(String opening, String closing) {
    return new CurrencyBook(Currency.USD, d("10000"),
        List.of(new Instrument("A", d("100"), d(opening), d(closing))), List.of());
  }

  private static FxRates ecb(Currency base, LocalDate session, String usd, String gbp) {
    return new FxRates(session, base, Currency.EUR, Map.of("USD", d(usd), "GBP", d(gbp)));
  }

  private static FxRates perDollar(LocalDate session, String gbp) {
    return new FxRates(session, Currency.GBP, Currency.USD, Map.of("GBP", d(gbp)));
  }

  private static void assertRounded(String expected, BigDecimal actual) {
    assertEquals(expected, actual.setScale(4, java.math.RoundingMode.HALF_EVEN).toPlainString());
  }

  private static void assertNumber(String expected, BigDecimal actual, String what) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> what + ": expected " + expected + ", got " + actual);
  }

  private static BigDecimal d(JsonNode value) {
    return d(value.asText());
  }

  private static BigDecimal d(String value) {
    return new BigDecimal(value);
  }
}
