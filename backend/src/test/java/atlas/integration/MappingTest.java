package atlas.integration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.domain.InvalidInputException;
import atlas.ingestion.Role;
import atlas.ingestion.SourceFile;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Every operation, and what happens to a row that the mapping does not cover. */
class MappingTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path LAYOUTS = Path.of("../example/layouts");
  private static final String HEADER = "Ref,When,Action,Paper,Count,Price,Cost,Net,Tax";

  private static SourceFile file(String text) {
    return SourceFile.of(text.getBytes(StandardCharsets.UTF_8));
  }

  /** A mapping of the columns above, changed as a test needs. */
  private static Mapping activity(Consumer<ObjectNode> change) throws Exception {
    ObjectNode m = (ObjectNode) JSON.readTree("""
        {"mapping_id": "test", "version": "3", "source": "Somebody", "role": "ACTIVITY",
         "format": {"delimiter": ",", "encoding": "UTF-8", "header_row": 1, "decimal": "."},
         "detect": ["Ref", "Action"],
         "columns": {"occurred_at": {"from": "When", "pattern": "dd/MM/yyyy HH:mm", "zone": "Europe/London"},
           "sequence": {"row_order": "AS_LISTED"}, "event_id": {"from": "Ref"}},
         "rows": [
           {"when": {"column": "Action", "values": ["Buy", "Sell"]}, "columns": {"type": {"constant": "TRADE"},
             "instrument_id": {"from": "Paper"}, "price": {"from": "Price"}, "fee": {"from": "Cost"},
             "amount": {"constant": ""},
             "units": {"from": "Count", "sign_from": "Action", "positive": ["Buy"], "negative": ["Sell"]}}}]}""");
    change.accept(m);
    return Mapping.read(SourceFile.of(JSON.writeValueAsBytes(m)));
  }

  private static Reading read(Mapping mapping, String... rows) {
    return Reading.of(mapping, file(HEADER + "\n" + String.join("\n", rows) + "\n"), Reading.Context.NONE);
  }

  private static String cell(Reading r, String column) {
    assertEquals(List.of(), r.rejected());
    return r.rows().getFirst().results().getFirst().get(column);
  }

  /** The column and the reason of the only row. */
  private static String refusal(Reading r) {
    assertEquals(1, r.rejected().size());
    assertEquals(List.of(), r.origins(), "a rejected row makes nothing");
    Reading.Cause cause = r.rejected().getFirst().causes().getFirst();
    return cause.column() + ": " + cause.message();
  }

  private static void invalid(String message, Consumer<ObjectNode> change) {
    InvalidInputException e = assertThrows(InvalidInputException.class, () -> activity(change));
    assertTrue(e.getMessage().contains(message), e.getMessage());
  }

  private static ObjectNode column(ObjectNode mapping, String name) {
    ObjectNode shared = (ObjectNode) mapping.get("columns");
    return (ObjectNode) (shared.has(name) ? shared : mapping.at("/rows/0/columns")).get(name);
  }

  private static Consumer<ObjectNode> replaced(String column, String json) {
    return m -> {
      ObjectNode shared = (ObjectNode) m.get("columns");
      try {
        (shared.has(column) ? shared : (ObjectNode) m.at("/rows/0/columns")).set(column, JSON.readTree(json));
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    };
  }

  @ParameterizedTest
  @ValueSource(strings = {"semicolon", "comma"})
  void bothInventedLayoutsGiveTheBytesOfTheExample(String layout) throws Exception {
    for (String name : List.of("activity", "opening-positions", "opening-cash", "control-positions", "control-cash")) {
      Mapping mapping = Mapping.read(SourceFile.read(LAYOUTS.resolve(layout + "/" + name + ".mapping.json")));
      SourceFile export = SourceFile.read(LAYOUTS.resolve(layout + "/" + name + ".csv"));
      assertTrue(mapping.fits(export));
      assertEquals(Files.readString(Path.of("../example/batches/" + name + ".csv")),
          new String(Reading.of(mapping, export, Reading.Context.NONE).result().content(), StandardCharsets.UTF_8), name);
    }
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"Buy|10|10", "Sell|10|-10", "Sell|+10|-10", "Sell|0|0", "Sell|0.00|0.00"})
  void theSignComesFromAnotherColumn(String action, String count, String expected) throws Exception {
    assertEquals(expected, cell(read(activity(m -> {}), "a,03/01/2025 14:00," + action + ",X," + count + ",2,1,,"), "units"));
  }

  @Test
  void aNumberCannotHaveTwoSigns() throws Exception {
    assertTrue(refusal(read(activity(m -> {}), "a,03/01/2025 14:00,Sell,X,-10,2,1,,")).startsWith("units: The mapping takes"));
  }

  @Test
  void anUnknownSideIsNotGuessed() throws Exception {
    Mapping m = activity(x -> ((ObjectNode) x.at("/rows/0/when")).putArray("values").add("Buy").add("Short"));
    assertEquals("units: The mapping does not say which sign this row has",
        refusal(read(m, "a,03/01/2025 14:00,Short,X,10,2,1,,")));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"1.234,50|1234.50", "1234,5|1234.5", "-1.234.567|-1234567", "+7|7", "0,000000000001|0.000000000001"})
  void aDecimalCommaIsRead(String given, String expected) throws Exception {
    Mapping m = activity(x -> ((ObjectNode) x.get("format")).put("decimal", ",").put("grouping", "."));
    assertEquals(expected, cell(read(m, "a,03/01/2025 14:00,Buy,X,1,\"" + given + "\",1,,"), "price"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"1.23", "1.2345", "12.34.567", ".123", "1,2,3", "1 000", "$1", "1e3", "(5)", "5-", " 5", "0,0000000000001", "1234567890123456789"})
  void aNumberThatCouldMeanSomethingElseIsRejected(String given) throws Exception {
    Mapping m = activity(x -> ((ObjectNode) x.get("format")).put("decimal", ",").put("grouping", "."));
    String refusal = refusal(read(m, "a,03/01/2025 14:00,Buy,X,1,\"" + given + "\",1,,"));
    assertTrue(refusal.startsWith("price: "), refusal);
    assertFalse(refusal.contains(given), "a value may be private");
  }

  @ParameterizedTest
  @CsvSource({"03/01/2025 14:00,2025-01-03T14:00:00Z", "03/07/2025 14:00,2025-07-03T14:00:00+01:00"})
  void aLocalTimeGetsTheOffsetOfItsDay(String given, String expected) throws Exception {
    assertEquals(expected, cell(read(activity(m -> {}), "a," + given + ",Buy,X,1,2,1,,"), "occurred_at"));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"30/03/2025 01:30|went forward", "26/10/2025 01:30|went back", "31/02/2025 12:00|pattern", "2025-01-03 12:00|pattern", "03/01/2025|pattern"})
  void aTimeThatNeverWasOrWasTwiceIsRejected(String given, String reason) throws Exception {
    String refusal = refusal(read(activity(m -> {}), "a," + given + ",Buy,X,1,2,1,,"));
    assertTrue(refusal.startsWith("occurred_at: ") && refusal.contains(reason), refusal);
  }

  @Test
  void anOffsetInTheExportAvoidsTheClockChange() throws Exception {
    Mapping m = activity(replaced("occurred_at", "{\"from\": \"When\", \"pattern\": \"yyyy-MM-dd HH:mm XXX\"}"));
    assertEquals("2025-10-26T01:30:00+01:00", cell(read(m, "a,2025-10-26 01:30 +01:00,Buy,X,1,2,1,,"), "occurred_at"));
  }

  @Test
  void oneRowBecomesTwoEventsAndTheSecondOnlyIfThereIsOne() throws Exception {
    Mapping m = activity(x -> x.withArray("rows").addAll(rules("""
        [{"when": {"column": "Action", "values": ["Dividend"]}, "columns": {"type": {"constant": "INCOME"},
          "instrument_id": {"from": "Paper"}, "units": {"constant": ""}, "price": {"constant": ""},
          "fee": {"constant": ""}, "amount": {"from": "Net"}}}]""")));
    Mapping split = activity(x -> {
      x.withArray("rows").addAll(rules("""
          [{"when": {"column": "Action", "values": ["Dividend"]}, "columns": {"type": {"constant": "INCOME"},
            "instrument_id": {"from": "Paper"}, "units": {"constant": ""}, "price": {"constant": ""},
            "fee": {"constant": ""}, "amount": {"from": "Net"}, "event_id": {"from": "Ref"}}},
           {"when": {"column": "Action", "values": ["Dividend"]}, "unless_zero": "Tax", "columns": {
            "type": {"constant": "TAX"}, "instrument_id": {"from": "Paper"}, "units": {"constant": ""},
            "price": {"constant": ""}, "fee": {"constant": ""}, "amount": {"from": "Tax", "sign": "NEGATIVE"},
            "event_id": {"from": "Ref", "suffix": "-tax"}}}]"""));
      ((ObjectNode) x.get("columns")).remove("event_id");
      ((ObjectNode) x.at("/rows/0/columns")).putObject("event_id").put("from", "Ref");
    });
    assertEquals(List.of(1), read(m, "d,03/01/2025 14:00,Dividend,X,,,,10,3").origins());
    Reading r = read(split, "d,03/01/2025 14:00,Dividend,X,,,,10,3", "e,03/01/2025 14:00,Dividend,X,,,,10,0.00",
        "f,03/01/2025 14:00,Dividend,X,,,,10,", "b,03/01/2025 15:00,Buy,X,1,2,1,,");
    assertEquals(List.of(1, 1, 2, 3, 4), r.origins());
    assertEquals(4, r.dataRows());
    assertEquals("""
        event_id,occurred_at,sequence,type,instrument_id,units,price,fee,amount
        d,2025-01-03T14:00:00Z,1,INCOME,X,,,,10
        d-tax,2025-01-03T14:00:00Z,2,TAX,X,,,,-3
        e,2025-01-03T14:00:00Z,3,INCOME,X,,,,10
        f,2025-01-03T14:00:00Z,4,INCOME,X,,,,10
        b,2025-01-03T15:00:00Z,5,TRADE,X,1,2,1,
        """, new String(r.result().content(), StandardCharsets.UTF_8));
    Reading unreadable = read(split, "d,03/01/2025 14:00,Dividend,X,,,,10,n/a");
    assertEquals("Tax: Number must be a decimal with at most 18 integral digits and 12 decimal places", refusal(unreadable));
  }

  private static com.fasterxml.jackson.databind.node.ArrayNode rules(String json) {
    try {
      return (com.fasterxml.jackson.databind.node.ArrayNode) JSON.readTree(json);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void anUnknownKindOfRowIsNamedAndTheRestIsStillRead() throws Exception {
    Reading r = read(activity(m -> {}), "a,03/01/2025 14:00,Buy,X,1,2,1,,", "b,03/01/2025 14:00,Spin-off,X,1,2,1,,",
        "c,03/01/2025 14:00,Sell,X,1,2,1,,", "d,too short");
    assertEquals(List.of(1, 3), r.origins());
    assertEquals(List.of(2, 4), r.rejected().stream().map(Reading.Row::number).toList());
    assertEquals(List.of(3, 5), r.rejected().stream().map(Reading.Row::line).toList());
    assertEquals("Action", r.rejected().getFirst().causes().getFirst().column());
    assertEquals("Row must have 9 fields", r.rejected().getLast().causes().getFirst().message());
  }

  @Test
  void everyMistakeOfARowIsNamed() throws Exception {
    Reading r = read(activity(m -> {}), "a,yesterday,Buy,X,ten,2,1,,");
    assertEquals(List.of("occurred_at", "units"), r.rejected().getFirst().causes().stream().map(Reading.Cause::column).toList());
  }

  @Test
  void headersTotalsAndEmptyLinesAreListedAndNotCounted() throws Exception {
    Mapping m = activity(x -> {
      ObjectNode format = ((ObjectNode) x.get("format")).put("header_row", 3);
      format.putObject("footer").put("column", "Ref").putArray("values").add("Total");
    });
    Reading r = Reading.of(m, file("Account,1\n\n" + HEADER + "\na,03/01/2025 14:00,Buy,X,1,2,1,,\n" + HEADER
        + "\n\nb,03/01/2025 14:00,Buy,X,1,2,1,,\nTotal,,,,2,,2,,\n"), Reading.Context.NONE);
    assertEquals(List.of("Repeated header", "Empty line", "Total"), r.skipped().stream().map(Reading.Row::skipped).toList());
    assertEquals(List.of(1, 4), r.origins());
    assertEquals(2, r.dataRows());
    assertEquals(List.of(4, 7), r.rows().stream().filter(x -> !x.results().isEmpty()).map(Reading.Row::line).toList());
  }

  /** Without the footer in the mapping a total is a row that nobody explained. */
  @Test
  void anUnexpectedTotalIsRejected() throws Exception {
    assertTrue(refusal(read(activity(m -> {}), "Total,,,,2,,2,,")).startsWith("Action: No rule"));
  }

  @Test
  void anExportWithoutRowsIsReadAndOneWithoutAHeaderIsNot() throws Exception {
    Mapping m = activity(x -> {});
    Reading r = Reading.of(m, file(HEADER + "\n"), Reading.Context.NONE);
    assertEquals(List.of(), r.rows());
    assertEquals(String.join(",", Role.ACTIVITY.columns()) + "\n", new String(r.result().content(), StandardCharsets.UTF_8));
    assertThrows(InvalidInputException.class, () -> Reading.of(m, file(""), Reading.Context.NONE));
    assertFalse(m.fits(file("")));
  }

  @Test
  void aColumnNobodyUsesIsListedAndAMissingOneStopsTheFile() throws Exception {
    Mapping m = activity(x -> {});
    assertEquals(List.of("Net", "Tax"), read(m).unused());
    assertEquals(List.of("Net", "Tax"), read(activity(x -> x.withArray("detect").add("Tax"))).unused(),
        "recognising an export by a column is not using it");
    InvalidInputException e = assertThrows(InvalidInputException.class, () -> Reading.of(m, file("Ref,Action,When\n"), Reading.Context.NONE));
    assertTrue(e.getMessage().contains("no column Paper"), e.getMessage());
    assertThrows(InvalidInputException.class, () -> Reading.of(m, file(HEADER + ",Price\n"), Reading.Context.NONE));
    assertEquals(List.of("Net", "Tax", "Net"), Reading.of(m, file(HEADER + ",Net\n"), Reading.Context.NONE).unused());
  }

  @Test
  void aDerivedIdIsStableAndSaysThatItIsDerived() throws Exception {
    Mapping m = activity(replaced("event_id", "{\"derived\": true}"));
    String row = "a,03/01/2025 14:00,Buy,X,1,2,1,,";
    List<String> ids = read(m, row, "b" + row.substring(1), row).rows().stream()
        .map(r -> r.results().getFirst().get("event_id")).toList();
    assertTrue(ids.stream().allMatch(i -> i.matches("derived-[0-9a-f]{24}-[12]")), ids.toString());
    assertEquals(3, Set.copyOf(ids).size());
    assertEquals(ids.getFirst().replaceAll("-1$", "-2"), ids.getLast());
    assertEquals(ids.getFirst(), read(m, "b" + row.substring(1), row).rows().getLast().results().getFirst().get("event_id"));
  }

  @Test
  void aListOfValuesIsComplete() throws Exception {
    Mapping m = activity(replaced("instrument_id", "{\"from\": \"Paper\", \"values\": {\"Apple\": \"US0378331005\"}}"));
    assertEquals("US0378331005", cell(read(m, "a,03/01/2025 14:00,Buy,Apple,1,2,1,,"), "instrument_id"));
    assertTrue(refusal(read(m, "a,03/01/2025 14:00,Buy,Pear,1,2,1,,")).startsWith("instrument_id: The mapping does not say"));
  }

  @Test
  void theEncodingIsStatedAndNeverReplaced() throws Exception {
    String text = HEADER.replace("Cost", "Gebühr") + "\na,03/01/2025 14:00,Buy,X,1,2,1,,\n";
    SourceFile old = SourceFile.of(text.getBytes(Charset.forName("windows-1252")));
    Consumer<ObjectNode> fee = replaced("fee", "{\"from\": \"Gebühr\"}");
    Mapping right = activity(fee.andThen(x -> ((ObjectNode) x.get("format")).put("encoding", "WINDOWS-1252")));
    assertEquals("1", cell(Reading.of(right, old, Reading.Context.NONE), "fee"));
    assertFalse(activity(fee).fits(old));
    assertThrows(InvalidInputException.class, () -> Reading.of(activity(fee), old, Reading.Context.NONE));
  }

  @Test
  void textWithCommasAndQuotesStaysOneCell() throws Exception {
    Reading r = read(activity(x -> {}), "\"a,\"\"b\",03/01/2025 14:00,Buy,X,1,2,1,,");
    assertTrue(new String(r.result().content(), StandardCharsets.UTF_8).contains("\n\"a,\"\"b\",2025"));
  }

  @Test
  void whatAMappingSaysMustBeCompleteAndClosed() {
    invalid("says nothing about fee", m -> ((ObjectNode) m.at("/rows/0/columns")).remove("fee"));
    invalid("unexpected field formula", m -> column(m, "price").put("formula", "Price * 2"));
    invalid("repeats event_id", m -> ((ObjectNode) m.at("/rows/0/columns")).putObject("event_id").put("from", "Ref"));
    invalid("unexpected field colour", m -> ((ObjectNode) m.get("columns")).putObject("colour").put("from", "Ref"));
    invalid("gives one value both signs", m -> column(m, "units").withArray("negative").add("Buy"));
    invalid("needs a zone", m -> column(m, "occurred_at").remove("zone"));
    invalid("needs a zone", m -> column(m, "occurred_at").put("pattern", "dd/MM/yyyy HH:mm XXX"));
    invalid("does not have a pattern", m -> column(m, "occurred_at").put("pattern", "dd/MM/yyyy hh:mm"));
    invalid("does not have a pattern", m -> column(m, "occurred_at").put("pattern", "dd/MM/yyyy"));
    invalid("may only hold the letters", m -> column(m, "occurred_at").put("pattern", "dd/MM/yyyy HH:mm VV"));
    invalid("must be a place", m -> column(m, "occurred_at").put("zone", "GMT+1"));
    invalid("not evidence", replaced("occurred_at", "{\"constant\": \"2025-01-03T10:00:00Z\"}"));
    invalid("must be a decimal", replaced("fee", "{\"constant\": \"free\"}"));
    invalid("must differ", m -> ((ObjectNode) m.get("format")).put("grouping", "."));
    invalid("mapping_id", m -> m.put("mapping_id", "Two words"));
    invalid("must be NEGATIVE", m -> column(m, "price").put("sign", "POSITIVE"));
    invalid("needs sign_from", m -> column(m, "price").putArray("negative").add("Buy"));
    invalid("detect", m -> m.putArray("detect"));
  }

  @Test
  void anOutputOutOfProportionIsRefused() throws Exception {
    Mapping m = activity(x -> {
      for (int i = 1; i < 20; i++) {
        x.withArray("rows").add(x.at("/rows/0").deepCopy());
      }
    });
    String big = "x".repeat(900_000);
    assertThrows(InvalidInputException.class, () -> read(m, "a,03/01/2025 14:00,Buy," + big + ",1,2,1,,"));
  }

  /** Random layouts of random rows. What renders them shares nothing with what reads them. */
  @ParameterizedTest
  @EnumSource(Role.class)
  void anyLayoutOfKnownRowsGivesThemBack(Role role) throws Exception {
    for (int seed = 0; seed < 40; seed++) {
      Random random = new Random(seed * 31L + role.ordinal());
      char delimiter = ",;\t|".charAt(random.nextInt(4));
      boolean comma = random.nextBoolean();
      String zone = List.of("America/New_York", "Europe/Berlin", "Asia/Tokyo").get(random.nextInt(3));
      String day = List.of("dd.MM.yyyy", "MM/dd/yyyy", "d MMM yyyy").get(random.nextInt(3));
      ObjectNode mapping = JSON.createObjectNode().put("mapping_id", "any").put("version", "1").put("source", "s")
          .put("role", role.name());
      mapping.putObject("format").put("delimiter", String.valueOf(delimiter)).put("encoding", "UTF-8")
          .put("header_row", 1).put("decimal", comma ? "," : ".").put("grouping", comma ? "." : ",");
      ObjectNode cells = mapping.putObject("columns");
      List<String> header = new ArrayList<>(role.columns().stream().map(c -> "My " + c).toList());
      header.add("Other");
      Collections.shuffle(header, random);
      mapping.putArray("detect").add(header.getFirst());
      for (String c : role.columns()) {
        ObjectNode cell = cells.putObject(c).put("from", "My " + c);
        if (Cell.DATES.contains(c)) {
          cell.put("pattern", day);
        } else if (Cell.TIMES.contains(c)) {
          cell.put("pattern", day + " HH:mm:ss").put("zone", zone);
        }
      }
      StringBuilder canonical = new StringBuilder(String.join(",", role.columns()) + "\n");
      StringBuilder export = new StringBuilder(String.join(String.valueOf(delimiter), header) + "\r\n");
      for (int row = random.nextInt(6); row >= 0; row--) {
        Map<String, String> shown = new java.util.HashMap<>(Map.of("Other", "seed " + seed));
        List<String> values = new ArrayList<>();
        for (String c : role.columns()) {
          LocalDate date = LocalDate.of(2025, 1 + random.nextInt(12), 1 + random.nextInt(28));
          LocalDateTime time = date.atTime(4 + random.nextInt(20), random.nextInt(60), random.nextInt(60));
          if (Cell.DATES.contains(c)) {
            values.add(date.toString());
            shown.put("My " + c, date.format(DateTimeFormatter.ofPattern(day, java.util.Locale.ENGLISH)));
          } else if (Cell.TIMES.contains(c)) {
            values.add(time.atZone(ZoneId.of(zone)).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            shown.put("My " + c, time.format(DateTimeFormatter.ofPattern(day + " HH:mm:ss", java.util.Locale.ENGLISH)));
          } else if (Cell.NUMBERS.contains(c)) {
            BigDecimal n = BigDecimal.valueOf(random.nextLong(-9_999_999_999L, 9_999_999_999L), random.nextInt(5));
            values.add(n.toPlainString());
            String us = String.format(java.util.Locale.US, "%,." + n.scale() + "f", n);
            shown.put("My " + c, comma ? us.replace(',', '#').replace('.', ',').replace('#', '.') : us);
          } else {
            String text = "t" + random.nextInt(1000) + (random.nextInt(4) == 0 ? ", \"x\"" : "");
            values.add(text);
            shown.put("My " + c, text);
          }
        }
        canonical.append(values.stream().map(v -> v.contains(",") ? quote(v) : v).collect(Collectors.joining(",", "", "\n")));
        export.append(header.stream().map(h -> quote(shown.get(h))).collect(Collectors.joining(String.valueOf(delimiter), "", "\r\n")));
      }
      Reading r = Reading.of(Mapping.read(SourceFile.of(JSON.writeValueAsBytes(mapping))), file(export.toString()), Reading.Context.NONE);
      assertEquals(canonical.toString(), new String(r.result().content(), StandardCharsets.UTF_8), role + " seed " + seed);
      assertEquals(List.of("Other"), r.unused());
    }
  }

  private static String quote(String text) {
    return '"' + text.replace("\"", "\"\"") + '"';
  }

  /** A mapping from before these columns existed makes the same file as ever. */
  @Test
  void aSecondCurrencyIsThereWithAllThreeColumnsOrNot() throws Exception {
    Consumer<ObjectNode> exchange = m -> m.withArray("rows").removeAll().addObject()
        .<ObjectNode>set("when", JSON.createObjectNode().put("column", "Action").<ObjectNode>set("values", JSON.createArrayNode().add("Fx")))
        .set("columns", rule("""
            {"type": {"constant": "CONVERSION"}, "instrument_id": {"constant": ""}, "units": {"constant": ""},
             "price": {"constant": ""}, "fee": {"from": "Cost"}, "amount": {"from": "Net", "sign": "NEGATIVE"},
             "currency": {"constant": "GBP"}, "other_currency": {"from": "Paper"}, "other_amount": {"from": "Tax"}}"""));
    Reading read = read(activity(exchange), "r-1,03/01/2025 10:00,Fx,USD,,,2,1610,2000");
    assertEquals(List.of(), read.rejected());
    assertEquals("""
        event_id,occurred_at,sequence,type,instrument_id,units,price,fee,amount,currency,other_currency,other_amount
        r-1,2025-01-03T10:00:00Z,1,CONVERSION,,,,2,-1610,GBP,USD,2000
        """, new String(read.result().content(), StandardCharsets.UTF_8));
    assertEquals(Role.ACTIVITY.columns(), activity(m -> { }).columns());
    invalid("other_currency", exchange.andThen(m -> ((ObjectNode) m.at("/rows/0/columns")).remove("other_currency")));
    invalid("mapping.rows must all have the columns currency, other_currency, other_amount or none of them",
        m -> {
          ObjectNode trade = m.at("/rows/0").deepCopy();
          exchange.accept(m);
          m.withArray("rows").add(trade);
        });
  }

  private static ObjectNode rule(String json) {
    try {
      return (ObjectNode) JSON.readTree(json);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void readingTwiceGivesTheSameBytes() throws Exception {
    Mapping m = activity(x -> {});
    assertArrayEquals(read(m, "a,03/01/2025 14:00,Buy,X,1,2,1,,").result().content(),
        read(m, "a,03/01/2025 14:00,Buy,X,1,2,1,,").result().content());
    assertNotEquals(read(m).result().sha256(), read(m, "a,03/01/2025 14:00,Buy,X,1,2,1,,").result().sha256());
  }
}
