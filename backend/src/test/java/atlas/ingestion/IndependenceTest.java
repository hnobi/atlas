package atlas.ingestion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.domain.InvalidInputException;
import atlas.ingestion.Independence.Fact;
import atlas.ingestion.Independence.Grounds;
import atlas.ingestion.Independence.Level;
import atlas.ingestion.Independence.Registered;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What the declarations of the example's sources say about each check. The example has every role. */
class IndependenceTest {
  private static final Path EXAMPLE = Path.of("..", "example");
  private static final LocalDate TODAY = LocalDate.of(2027, 1, 4);

  private final Map<String, Registered> sources = new HashMap<>();

  @BeforeEach
  void registerAndConfirmAll() throws Exception {
    for (String file : List.of("order-system", "custodian", "administrator", "prices", "rates")) {
      put(text(file), TODAY);
    }
  }

  private static String text(String file) throws Exception {
    return Files.readString(EXAMPLE.resolve("sources/" + file + ".json"));
  }

  private void put(String json, LocalDate until) {
    SourceDeclaration d = SourceDeclaration.read(json.getBytes(StandardCharsets.UTF_8));
    sources.put(Independence.key(d.name()), new Registered(d, until));
  }

  /** Changes one declaration. */
  private void change(String file, String from, String to) throws Exception {
    String text = text(file);
    assertTrue(text.contains(from), text);
    put(text.replace(from, to), TODAY);
  }

  private Grounds of(Fact fact) {
    RunManifest set = BatchValidator.manifest(
        SourceFile.read(EXAMPLE.resolve("batches-valuation-break/manifest.json")), false);
    return Independence.of(set, sources, TODAY).get(fact.ordinal());
  }

  private void expect(Fact fact, Level level, String reason) {
    assertEquals(new Grounds(fact, level, reason), of(fact));
  }

  @Test
  void eachFactIsJudgedAlone() {
    expect(Fact.UNITS, Level.INDEPENDENT, "Confirmed until 2027-01-04");
    expect(Fact.CASH, Level.INDEPENDENT, "Confirmed until 2027-01-04");
    // The administrator values at the prices that Atlas uses.
    expect(Fact.EXTERNAL_VALUATION, Level.SHARED_SOURCE,
        "Fabricated administrator and Fabricated price file both rest on Fabricated price file");
  }

  @Test
  void aValuationAtOtherPricesIsIndependent() throws Exception {
    change("administrator", "\"Fabricated price file\"", "\"Another vendor\"");
    expect(Fact.EXTERNAL_VALUATION, Level.INDEPENDENT, "Confirmed until 2027-01-04");
  }

  @Test
  void anUpstreamOfPricesDoesNotMakeUnitsDependent() throws Exception {
    change("custodian", "\"upstreams\": []", "\"upstreams\": [\"Fabricated price file\"]");
    assertEquals(Level.INDEPENDENT, of(Fact.UNITS).level());
  }

  @Test
  void anotherNameOfTheSameOperatorIsTheSameParty() throws Exception {
    change("custodian", "Example custodian bank", "example MANAGER");
    assertEquals(Level.SAME_PARTY, of(Fact.UNITS).level());
    assertEquals(Level.SAME_PARTY, of(Fact.CASH).level());
  }

  @ParameterizedTest
  @CsvSource({"Example custody ledger, example order management", "'\"upstreams\": []', '\"upstreams\": [\"Example order management\"]'",
      "'\"upstreams\": []', '\"upstreams\": [\"FABRICATED order system\"]'"})
  void aSharedSystemOrUpstreamIsASharedSource(String from, String to) throws Exception {
    change("custodian", from, to);
    assertEquals(Level.SHARED_SOURCE, of(Fact.UNITS).level());
  }

  /** Two sources that only have a third one in common. */
  @Test
  void aCommonSupplierIsASharedSource() throws Exception {
    change("custodian", "\"upstreams\": []", "\"upstreams\": [\"Settlement hub\"]");
    change("order-system", "\"upstreams\": []", "\"upstreams\": [\"settlement hub\"]");
    expect(Fact.UNITS, Level.SHARED_SOURCE, "Fabricated custodian and Fabricated order system both rest on Settlement hub");
  }

  @Test
  void aConnectionCountsWithoutConfirmationAndItsAbsenceDoesNot() throws Exception {
    put(text("custodian"), null);
    expect(Fact.UNITS, Level.UNKNOWN, "Nobody has confirmed the declaration of Fabricated custodian");
    put(text("custodian").replace("Example custodian bank", "Example manager"), null);
    assertEquals(Level.SAME_PARTY, of(Fact.UNITS).level());
  }

  @Test
  void aConfirmationEndsAfterItsLastDay() throws Exception {
    put(text("order-system"), TODAY.minusDays(1));
    expect(Fact.CASH, Level.UNKNOWN, "The confirmation of Fabricated order system ended on 2027-01-03");
  }

  @Test
  void whatIsNotRegisteredIsUnknown() throws Exception {
    sources.remove(Independence.key("Fabricated custodian"));
    expect(Fact.UNITS, Level.UNKNOWN, "Fabricated custodian is not registered");
    sources.remove(Independence.key("Fabricated FX file"));
    assertEquals(Level.SHARED_SOURCE, of(Fact.EXTERNAL_VALUATION).level()); // The worst that is known.
    change("administrator", "\"Fabricated price file\"", "\"Another vendor\"");
    expect(Fact.EXTERNAL_VALUATION, Level.UNKNOWN, "Fabricated FX file is not registered");
  }

  @Test
  void aSourceCountsOnlyForItsRoles() throws Exception {
    change("custodian", "\"CONTROL_POSITIONS\",", "");
    expect(Fact.UNITS, Level.UNKNOWN, "Fabricated custodian is not registered for CONTROL_POSITIONS");
    assertEquals(Level.INDEPENDENT, of(Fact.CASH).level());
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {
      "\"operator\": \"Example custodian bank\"|\"operator\": \" \"|source.operator",
      "\"version\"|\"revision\"|source has unexpected field revision",
      "\"CONTROL_CASH\"|\"CONTROL_POSITIONS\"|source.roles names a role twice",
      "\"CONTROL_CASH\"|\"CASH\"|source.roles must be one of",
      "\"TRADE_DATE\"|\"DAILY\"|source.basis must be one of",
      "America/New_York|New York|source.time_zone must be a zone",
      "\"upstreams\": []|\"upstreams\": [1]|source.upstreams must hold strings"})
  void anUnclearDeclarationIsRefused(String from, String to, String message) throws Exception {
    String text = text("custodian");
    assertTrue(text.contains(from), from);
    String said = assertThrows(InvalidInputException.class,
        () -> SourceDeclaration.read(text.replace(from, to).getBytes(StandardCharsets.UTF_8))).getMessage();
    assertTrue(said.startsWith(message), said);
  }
}
