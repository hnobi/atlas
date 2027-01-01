package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import atlas.adapters.Database;
import atlas.application.ScheduleService;
import atlas.ingestion.SourceFile;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** One share under several names, from the proposal to the same holding. */
class InstrumentsIT extends SessionTestBase {
  /** What the example files call it, so that they can be used beside exports that do not. */
  private static final String ID = "US0378331005";
  private static final String BY_ISIN = "{\"identifier\": \"ISIN\", \"from\": \"%s\"}";
  private static final String BY_TICKER = "{\"identifier\": \"TICKER\", \"from\": \"%s\", \"venue\": {\"constant\": \"XNAS\"}}";
  private Session oscar;
  private String instruments;

  @BeforeEach
  void people() throws Exception {
    grant("oscar", "OPERATIONS");
    oscar = new Session("oscar");
    instruments = "/v1/books/" + bookId + "/instruments";
    sources();
  }

  private static ObjectNode identifier(String scheme, String value, String from, String to) {
    ObjectNode i = JSON.createObjectNode().put("scheme", scheme).put("value", value).put("validFrom", from).put("validTo", to);
    return scheme.equals("TICKER") ? i.put("venue", "XNAS") : i;
  }

  private static ObjectNode instrument(String id, ObjectNode... identifiers) {
    ObjectNode body = JSON.createObjectNode().put("instrumentId", id).put("name", "Apple").put("assetClass", "EQUITY")
        .put("issuer", "Apple Inc.").put("country", "US");
    body.putArray("listings").addObject().put("venue", "XNAS").put("currency", "USD").put("priceUnit", "USD").put("primary", true);
    ArrayNode names = body.putArray("identifiers");
    List.of(identifiers).forEach(names::add);
    return body;
  }

  private static ObjectNode apple() {
    return instrument(ID, identifier("ISIN", ID, "2000-01-01", null), identifier("TICKER", "AAPL", "2000-01-01", null));
  }

  private Reply propose(Session who, ObjectNode body, int replaces) throws Exception {
    return who.send(instruments, key(), null, replaces == 0 ? body : body.deepCopy().put("replaces", replaces));
  }

  private Reply confirm(Session who, String id, int version) throws Exception {
    return who.send(instruments + "/" + id + "/" + version + "/confirmations", key(), null, Map.of("evidence", "Annual report, page 1"));
  }

  private void agreed(ObjectNode body, int replaces) throws Exception {
    Reply proposed = propose(operations, body, replaces);
    assertEquals(201, proposed.status(), () -> text(proposed));
    Reply confirmed = confirm(oscar, body.get("instrumentId").asText(), replaces + 1);
    assertEquals(201, confirmed.status(), () -> text(confirmed));
  }

  /** The example mapping, which looks its instruments up instead of taking what the export calls them. */
  private void lookUp(String name, String column, String rule) throws Exception {
    String text = Files.readString(mapping("semicolon", name));
    String before = text;
    text = text.replaceAll("(\"instrument_id\": )\\{\\s*\"from\": \"" + column + "\"\\s*}", "$1" + rule.formatted(column));
    assertFalse(text.equals(before), text);
    assertEquals(0, register(Files.writeString(made.resolve("lookup.json"), text)));
    assertEquals(0, activate("semicolon-" + name, "1", "Ben"));
  }

  private String place(String role) throws Exception {
    for (JsonNode p : session().get("places")) {
      if (p.get("role").asText().equals(role)) {
        return p.at("/file/id").asText();
      }
    }
    throw new AssertionError(role);
  }

  private String replace(String role, byte[] content) throws Exception {
    String old = place(role);
    String id = id(upload("Other.csv", content, "replaces", old));
    JsonNode batch = null;
    for (JsonNode b : JSON.readTree(EXAMPLES.resolve("batches/manifest.json").toFile()).get("batches")) {
      batch = b.get("role").asText().equals(role) ? b : batch;
    }
    assertEquals(200, state(id, stated(batch)).status());
    return id;
  }

  private Reply again(String file, String version) throws Exception {
    return operations.send(path() + "/files/" + file + "/reading", key(), version, Map.of());
  }

  private ScheduleService schedule() {
    return new ScheduleService(Database.from(environment), Clock.fixed(Instant.parse("2025-01-03T12:00:00Z"), ZoneOffset.UTC));
  }

  private List<String> open() throws Exception {
    List<String> subjects = new ArrayList<>();
    JsonNode waiting = analyst.get("/v1/books/" + bookId + "/waiting").json();
    waiting.get("instrumentIncidents").forEach(i -> subjects.add(i.get("subject").asText()));
    waiting.get("incidents").forEach(i -> assertFalse(i.get("kind").asText().contains("INSTRUMENT"), i.toString()));
    return subjects;
  }

  @Test
  void anIsinInOneFileAndATickerInAnotherAreOneHolding() throws Exception {
    collect(null);
    String plain = calculatedImport(imported());
    agreed(apple(), 0);
    lookUp("activity", "Security", BY_ISIN);
    lookUp("opening-positions", "Security", BY_ISIN);
    lookUp("control-positions", "Paper", BY_TICKER);
    use("semicolon", "opening-cash", "control-cash");
    collect("semicolon");
    assertEquals(1, file(place("CONTROL_POSITIONS")).at("/reading/rowsRejected").asInt(), "the export still has the ISIN");
    replace("CONTROL_POSITIONS", export("semicolon", "control-positions", ID, "AAPL"));
    assertEquals("[\"" + ID + "/1\"]", file(place("CONTROL_POSITIONS")).at("/reading/instruments").toString());

    String manifest = imported();
    String run = calculatedImport(manifest);
    assertEquals(figures(plain), figures(run));
    JsonNode holdings = analyst.get(runPath(run) + "/holdings").json().get("items");
    assertEquals(1, holdings.size(), holdings.toString());
    JsonNode row = analyst.get(runPath(run) + "/source-row?file=control-positions-2025-01-03.csv&row=1").json();
    assertEquals(ID, row.at("/values/1/value").asText());
    assertEquals("AAPL", row.at("/original/values/1/value").asText());
    JsonNode stored = JSON.readTree(new String(contentOf(manifest), java.nio.charset.StandardCharsets.UTF_8));
    int pinned = 0;
    for (JsonNode b : stored.get("batches")) {
      boolean looked = List.of("ACTIVITY", "OPENING_POSITIONS", "CONTROL_POSITIONS").contains(b.at("/decided/role").asText());
      assertEquals(looked ? "[\"" + ID + "/1\"]" : "", b.at("/decided/instruments").toString());
      pinned += looked ? 1 : 0;
    }
    assertEquals(3, pinned);
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
  }

  private byte[] contentOf(String manifest) throws Exception {
    try (Connection c = asOwner(); Statement s = c.createStatement(); var r = s.executeQuery(
        "select f.content from manifest m join source_file f on f.organisation_id = m.organisation_id and f.sha256 = m.sha256 "
            + "where m.id = '" + manifest + "'")) {
      assertTrue(r.next());
      return r.getBytes(1);
    }
  }

  @Test
  void withoutLookingUpTwoNamesDoNotPass() throws Exception {
    use("semicolon");
    collect("semicolon");
    replace("CONTROL_POSITIONS", export("semicolon", "control-positions", ID, "AAPL"));
    Reply r = check();
    assertFalse(r.json().at("/preview/accepted").asBoolean());
    assertTrue(text(r).contains("UNKNOWN_INSTRUMENT"), text(r));
  }

  @Test
  void aTickerChangeKeepsTheHolding() throws Exception {
    agreed(instrument(ID, identifier("ISIN", ID, "2000-01-01", null), identifier("TICKER", "OLDX", "2000-01-01", "2025-01-02"), identifier("TICKER", "NEWX", "2025-01-03", null)), 0);
    lookUp("activity", "Security", BY_TICKER);
    lookUp("opening-positions", "Security", BY_TICKER);
    lookUp("control-positions", "Paper", BY_TICKER);
    use("semicolon", "opening-cash", "control-cash");
    collect("semicolon");
    replace("ACTIVITY", export("semicolon", "activity", ID, "NEWX"));
    replace("OPENING_POSITIONS", export("semicolon", "opening-positions", ID, "NEWX"));
    assertEquals(1, file(place("OPENING_POSITIONS")).at("/reading/rowsRejected").asInt(), "it had its old name then");
    replace("OPENING_POSITIONS", export("semicolon", "opening-positions", ID, "OLDX"));
    replace("CONTROL_POSITIONS", export("semicolon", "control-positions", ID, "NEWX"));
    String run = calculatedImport(imported());
    JsonNode holding = analyst.get(runPath(run) + "/holdings").json().get("items");
    assertEquals(1, holding.size());
    assertEquals("READY_FOR_REVIEW", analyst.get(runPath(run)).json().get("data").asText());
  }

  @Test
  void anUnknownNameWaitsForAPersonAndTheStoredFileIsReadAgain() throws Exception {
    lookUp("control-positions", "Paper", BY_TICKER);
    schedule().set(ORGANISATION, BOOK, SourceFile.read(EXAMPLES.resolve("batches/calendar.json")), LocalDate.parse("2025-01-03"),
        Duration.ofHours(6), Files.createDirectories(made.resolve("inbox")));
    String file = id(upload("Custody.csv", export("semicolon", "control-positions", ID, "AAPL")));
    JsonNode before = file(file);
    assertEquals(1, before.at("/reading/rowsRejected").asInt());
    assertEquals(0, operations.get(instruments).json().get("items").size(), "nothing is created");
    JsonNode unknown = operations.get(instruments).json().get("unknown");
    assertEquals("[{\"scheme\":\"TICKER\",\"value\":\"AAPL\",\"venue\":\"XNAS\",\"day\":\"2025-01-03\",\"session\":\"2025-01-03\","
        + "\"file\":\"Custody.csv\",\"found\":false}]", unknown.toString());
    schedule().check();
    assertEquals(List.of("TICKER AAPL at XNAS, session 2025-01-03"), open());

    assertEquals(201, propose(operations, apple(), 0).status());
    assertFalse(operations.get(instruments).json().at("/unknown/0/found").asBoolean(), "nobody has confirmed it");
    assertEquals(1, again(file, session().get("version").asText()).json().findValue("rowsRejected").asInt());
    assertEquals(201, confirm(oscar, ID, 1).status());
    assertTrue(operations.get(instruments).json().at("/unknown/0/found").asBoolean());
    schedule().check();
    assertEquals(List.of(), open());
    assertEquals("No confirmed instrument had this name on 2025-01-03",
        operations.get(path() + "/files/" + file + "/reading").json().findValue("message").asText(), "as it was read");

    String version = session().get("version").asText();
    refused(again(file, "\"old\""), 412, "SESSION_CHANGED");
    Reply read = again(file, version);
    assertEquals(200, read.status(), () -> text(read));
    refused(again(file, version), 412, "SESSION_CHANGED");
    JsonNode after = file(file);
    assertEquals(0, after.at("/reading/rowsRejected").asInt());
    for (String kept : List.of("receivedAt", "uploadedBy", "name", "sha256")) {
      assertEquals(before.get(kept), after.get(kept));
    }
    assertEquals(0, operations.get(instruments).json().get("unknown").size());
    String plain = id(upload("instruments.csv", Files.readAllBytes(EXAMPLES.resolve("batches/instruments.csv"))));
    refused(again(plain, session().get("version").asText()), 422, "NOT_MAPPED");
    refused(again("00000000-0000-0000-0000-000000000000", session().get("version").asText()), 404, "NOT_FOUND");
  }

  @Test
  void aChangedInstrumentHoldsTheFilesThatUsedIt() throws Exception {
    agreed(apple(), 0);
    agreed(instrument("other", identifier("TICKER", "OTHR", "2000-01-01", null)), 0);
    lookUp("control-positions", "Paper", BY_TICKER);
    String file = id(upload("Custody.csv", export("semicolon", "control-positions", ID, "AAPL")));
    agreed(instrument("other", identifier("TICKER", "OTHE", "2000-01-01", null)), 1);
    assertTrue(file(file).at("/reading/current").asBoolean(), "another instrument does not matter");
    assertEquals(201, propose(operations, instrument(ID, identifier("ISIN", ID, "2000-01-01", null), identifier("TICKER", "AAPL", "2001-01-01", null)), 1).status());
    assertTrue(file(file).at("/reading/current").asBoolean(), "a proposal does not count");
    assertEquals(201, confirm(oscar, ID, 2).status());
    assertFalse(file(file).at("/reading/current").asBoolean());
    assertEquals(200, again(file, session().get("version").asText()).status());
    assertTrue(file(file).at("/reading/current").asBoolean());
    assertEquals("[\"" + ID + "/2\"]", file(file).at("/reading/instruments").toString());
  }

  @Test
  void onePersonProposesAndAnotherConfirms() throws Exception {
    Reply first = propose(operations, apple(), 0);
    assertEquals(201, first.status(), () -> text(first));
    assertEquals(1, propose(operations, apple(), 0).json().get("version").asInt(), "the same again");
    refused(propose(oscar, apple(), 0), 409, "NOTHING_CHANGED");
    refused(confirm(operations, ID, 1), 403, "SAME_PERSON");
    refused(confirm(oscar, ID, 2), 404, "NOT_FOUND");
    refused(confirm(oscar, "none", 1), 404, "NOT_FOUND");
    refused(propose(oscar, instrument(ID, identifier("ISIN", ID, "2000-01-01", null), identifier("TICKER", "X", "2000-01-01", null)), 0), 409, "ID_TAKEN");
    assertEquals(2, propose(oscar, instrument(ID, identifier("ISIN", ID, "2000-01-01", null), identifier("TICKER", "X", "2000-01-01", null)), 1).json().get("version").asInt());
    refused(propose(operations, instrument(ID, identifier("ISIN", ID, "2000-01-01", null), identifier("TICKER", "Y", "2000-01-01", null)), 1), 412, "INSTRUMENT_CHANGED");
    refused(confirm(oscar, ID, 1), 412, "INSTRUMENT_CHANGED");
    JsonNode item = operations.get(instruments).json().at("/items/0");
    assertFalse(item.has("current"), item.toString());
    assertEquals(2, item.at("/proposed/version").asInt());
    Reply confirmed = confirm(operations, ID, 2);
    assertEquals("olga", confirmed.json().get("confirmedBy").asText());
    assertEquals(201, confirm(operations, ID, 2).status(), "the answer was lost");
    item = operations.get(instruments).json().at("/items/0");
    assertFalse(item.has("proposed"), item.toString());
    assertEquals(2, operations.get(instruments + "/" + ID).json().get("versions").size());
    refused(propose(operations, instrument("us0378331005x", identifier("ISIN", "US0378331006", "2000-01-01", null)), 0), 400, "BAD_REQUEST");
  }

  @Test
  void oneNameBelongsToOneInstrumentAtATime() throws Exception {
    agreed(instrument("old", identifier("TICKER", "X", "2000-01-01", null)), 0);
    refused(propose(operations, instrument("new", identifier("TICKER", "X", "2025-01-01", null)), 0), 422, "NAME_TAKEN");
    refused(propose(operations, instrument("OLD", identifier("TICKER", "Z", "2025-01-01", null)), 0), 409, "ID_TAKEN");
    refused(propose(operations, instrument("OLD", identifier("TICKER", "Z", "2025-01-01", null)), 1), 409, "ID_TAKEN");
    agreed(instrument("old", identifier("TICKER", "X", "2000-01-01", "2024-12-31")), 1);
    // Both may be proposed, and then only one of them can be confirmed.
    assertEquals(201, propose(operations, instrument("new", identifier("TICKER", "X", "2025-01-01", null)), 0).status());
    assertEquals(201, propose(operations, instrument("newer", identifier("TICKER", "X", "2025-06-01", null)), 0).status());
    List<Integer> answers = new ArrayList<>(together(List.of(() -> confirm(oscar, "new", 1).status(), () -> confirm(oscar, "newer", 1).status())));
    answers.sort(null);
    assertEquals(List.of(201, 422), answers);
  }

  @Test
  void onlyOperationsOfEveryBookChangesInstruments() throws Exception {
    agreed(apple(), 0);
    refused(analyst.get(instruments), 403, "ROLE_REQUIRED");
    refused(propose(analyst, apple(), 1), 403, "ROLE_REQUIRED");
    assertEquals(404, new Session("stranger").get(instruments).status());
    assertEquals(0, atlas("register", ORGANISATION, "Another book").exit());
    assertFalse(operations.get(instruments).json().get("mayChange").asBoolean());
    refused(propose(operations, instrument("x", identifier("TICKER", "X", "2000-01-01", null)), 0), 403, "ALL_BOOKS_REQUIRED");
    refused(confirm(oscar, ID, 1), 403, "ALL_BOOKS_REQUIRED");
  }

  @Test
  void theDatabaseKeepsEveryVersion() throws Exception {
    agreed(apple(), 0);
    try (Connection c = asOwner(); Statement s = c.createStatement()) {
      for (String table : List.of("instrument", "instrument_version", "listing", "identifier", "instrument_confirmation")) {
        assertThrows(SQLException.class, () -> s.execute("delete from " + table), table);
      }
      assertThrows(SQLException.class, () -> s.execute("update identifier set value = 'X'"));
      assertThrows(SQLException.class, () -> s.execute("insert into instrument_confirmation (organisation_id, instrument_version_id, "
          + "proposed_by, confirmed_by, evidence) select organisation_id, id, proposed_by, upper(proposed_by), 'x' from instrument_version"));
    }
  }
}
