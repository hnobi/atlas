package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Exports in another layout, from the upload to the row behind a figure. */
class MappingsIT extends SessionTestBase {
  @Test
  void figuresOfBothLayoutsAreTheSameAndLeadToTheOriginalRow() throws Exception {
    sources();
    use("semicolon");
    use("comma");
    collect(null);
    String plain = calculatedImport(imported());
    collect("semicolon");
    String one = calculatedImport(imported());
    String publication = publish(one);
    JsonNode input = analyst.get(runPath(one) + "/publications/" + publication + "/report.json").json().get("inputs").get(3);
    assertEquals("Download activity.csv semicolon-activity/1", input.get("original_name").asText() + " "
        + input.get("mapping_version").asText());
    assertTrue(text(analyst.get(runPath(one) + "/publications/" + publication + "/report.html")).contains(
        "activity-2025-01-03.csv was made from Download activity.csv with the mapping semicolon-activity/1"));

    collect("comma");
    String two = calculatedImport(imported());
    assertEquals(figures(plain), figures(one));
    assertEquals(figures(plain), figures(two));

    String row = "/source-row?file=activity-2025-01-03.csv&row=2";
    JsonNode as = analyst.get(runPath(one) + row).json();
    assertEquals("fill-1", as.at("/values/0/value").asText());
    JsonNode original = as.get("original");
    assertEquals("Download activity.csv semicolon-activity/1 row 2 line 4", original.get("file").asText() + " "
        + original.get("mapping").asText() + " row " + original.get("row").asInt() + " line " + original.get("line").asInt());
    assertEquals("{\"column\":\"Pieces\",\"value\":\"10\"}", original.at("/values/5").toString());
    assertEquals(3, analyst.get(runPath(two) + row).json().at("/original/line").asInt());
    JsonNode asItCame = analyst.get(runPath(plain) + row).json();
    assertFalse(asItCame.has("original"), asItCame.toString());
    assertEquals(as.get("values"), asItCame.get("values"));

    for (String wrong : List.of("file=activity-2025-01-03.csv&row=3", "file=activity-2025-01-03.csv&row=0", "file=none.csv&row=1")) {
      assertEquals(404, analyst.get(runPath(one) + "/source-row?" + wrong).status(), wrong);
    }
    assertEquals(404, new Session("stranger").get(runPath(one) + row).status());
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
  }

  @Test
  void aRejectedRowIsShownAndHoldsTheSessionBack() throws Exception {
    sources();
    use("semicolon");
    collect("semicolon");
    JsonNode places = session().get("places");
    String activity = null;
    for (JsonNode p : places) {
      activity = p.get("role").asText().equals("ACTIVITY") ? p.at("/file/id").asText() : activity;
    }
    byte[] broken = export("semicolon", "activity", "Total;", "x-1;03.01.2025;11:00:00;Spin-off;X;1;1;1;;Invented\nTotal;");
    String id = id(upload("Broken.csv", broken, "replaces", activity));
    assertEquals(1, file(id).at("/reading/rowsRejected").asInt());
    JsonNode example = JSON.createObjectNode().put("producing_system", "Fabricated order system").put("export_id", "e")
        .put("exported_at", "2025-01-03T20:00:00-05:00").put("row_count", 3);
    assertEquals(200, state(id, stated(example)).status());
    assertFalse(session().get("ready").asBoolean());
    refused(check(), 422, "SESSION_INCOMPLETE");

    JsonNode reading = operations.get(path() + "/files/" + id + "/reading").json();
    assertEquals("3 sent, 1 rejected, 1 skipped, 2 made", reading.get("rowsSent").asInt() + " sent, "
        + reading.get("rowsRejected").asInt() + " rejected, " + reading.get("rowsSkipped").asInt() + " skipped, "
        + reading.get("rowsMade").asInt() + " made");
    assertEquals("[\"Remark\"]", reading.get("unusedColumns").toString());
    assertEquals("Kind", reading.at("/rows/2/causes/0/column").asText());
    assertEquals("Total", reading.at("/rows/3/skipped").asText());
    assertEquals(403, analyst.get(path() + "/files/" + id + "/reading").status());

    // The export has three rows to count, and a total is none of them.
    String fixed = id(upload("Fixed.csv", export("semicolon", "activity"), "replaces", id));
    assertEquals(200, state(fixed, stated(example)).status());
    JsonNode checked = check().json().get("preview");
    assertEquals("ROW_COUNT_MISMATCH", checked.at("/problems/0/code").asText());
    assertTrue(checked.at("/problems/0/message").asText().endsWith("file has 2"), checked.toString());
  }

  /** A dividend with tax is one row for its source and two for Atlas. */
  @Test
  void aStatedCountIsComparedWithTheRowsThatWereSent() throws Exception {
    sources();
    use("comma", "activity");
    String dividend = "d-1,2025-01-03 11:00:00 -05:00,DIVIDEND,US0378331005,,,,10,3,Invented\n";
    byte[] export = (new String(export("comma", "activity"), StandardCharsets.UTF_8) + dividend).getBytes(StandardCharsets.UTF_8);
    for (JsonNode b : JSON.readTree(EXAMPLES.resolve("batches/manifest.json").toFile()).get("batches")) {
      boolean activity = b.get("role").asText().equals("ACTIVITY");
      String id = id(upload(b.get("file").asText(), activity ? export
          : Files.readAllBytes(EXAMPLES.resolve("batches/" + b.get("file").asText()))));
      assertEquals(200, state(id, activity ? stated(b).put("rowCount", 3) : stated(b)).status());
    }
    JsonNode preview = check().json().get("preview");
    assertFalse(preview.get("problems").toString().contains("ROW_COUNT_MISMATCH"), preview.get("problems").toString());
    for (JsonNode b : preview.get("batches")) {
      if (b.get("role").asText().equals("ACTIVITY")) {
        assertEquals("3 declared, 4 read", b.get("rowsDeclared").asInt() + " declared, " + b.get("rowsRead").asInt() + " read");
      }
    }
  }

  /** A mapping that was found to be wrong must not get into an import through a draft that was ready before. */
  @Test
  void aReadySessionWaitsAgainOnceItsMappingIsReplaced() throws Exception {
    sources();
    use("comma");
    collect("comma");
    String checked = check().json().get("version").asText();
    assertTrue(session().get("ready").asBoolean());
    assertEquals(0, register(mapping("comma", "activity", "\"version\": \"1\"", "\"version\": \"2\"")));
    assertTrue(session().get("ready").asBoolean(), "nobody has activated it");
    assertEquals(0, activate("comma-activity", "2", "Ben"));
    assertFalse(session().get("ready").asBoolean());
    refused(operations.send(path() + "/confirmations", key(), checked, Map.of()), 422, "SESSION_INCOMPLETE");
    refused(check(), 422, "SESSION_INCOMPLETE");
  }

  /** The row number in the file that Atlas made means nothing to the person who sent the export. */
  @Test
  void aProblemNamesTheRowOfTheExport() throws Exception {
    sources();
    use("comma");
    collect("comma");
    JsonNode activity = null;
    for (JsonNode p : session().get("places")) {
      activity = p.get("role").asText().equals("ACTIVITY") ? p.get("file") : activity;
    }
    String header = "Ref,Executed,Action,ISIN,Quantity,Price,Commission,Net,Tax withheld,Desk\n";
    byte[] repeated = export("comma", "activity", "fill-1,", header + "fill-1,", ",242,", ",0,");
    String id = id(upload("Repeated.csv", repeated, "replaces", activity.get("id").asText()));
    ObjectNode body = JSON.createObjectNode().put("producingSystem", "fabricated ORDER system").put("complete", true);
    assertEquals(200, state(id, body).status());
    JsonNode problem = check().json().at("/preview/problems/0");
    assertEquals("price 2 3", problem.get("field").asText() + " " + problem.get("row").asInt() + " "
        + problem.get("originalRow").asInt());

    refused(state(id, body.deepCopy().put("producingSystem", "Fabricated custodian")), 400, "BAD_REQUEST");
  }

  @Test
  void onlyAnActiveMappingIsUsedAndTheLatestActivationCounts() throws Exception {
    sources();
    byte[] cash = export("comma", "control-cash");
    refused(upload("c.csv", cash), 422, "UNKNOWN_COLUMNS");
    assertEquals(0, register(mapping("comma", "control-cash")));
    assertEquals(0, register(mapping("comma", "control-cash")), "the same again changes nothing");
    refused(upload("c.csv", cash), 422, "UNKNOWN_COLUMNS");
    var author = atlas("activate-mapping", ORGANISATION, "comma-control-cash", "1", "Invented sample", "aDA");
    assertEquals(2, author.exit());
    assertTrue(author.json().toString().contains("Somebody else has to activate"), author.json().toString());
    assertEquals(0, activate("comma-control-cash", "1", "Ben"));
    String id = id(upload("c.csv", cash));
    assertEquals("comma-control-cash/1", file(id).at("/reading/mapping").asText());
    assertEquals(id, id(upload("c.csv", cash)), "the same file again changes nothing");

    String[] second = {"\"version\": \"1\"", "\"version\": \"2\""};
    assertEquals(2, register(mapping("comma", "control-cash", "Ledger balance", "Cash balance")), "version 1 is taken");
    assertEquals(0, register(mapping("comma", "control-cash", second)));
    assertTrue(file(id).at("/reading/current").asBoolean(), "version 2 is not active yet");
    assertEquals(0, activate("comma-control-cash", "2", "Ben"));
    assertFalse(file(id).at("/reading/current").asBoolean());
    refused(upload("c.csv", cash), 409, "PLACE_TAKEN");
    String again = id(upload("c.csv", cash, "replaces", id));
    assertEquals("comma-control-cash/2", file(again).at("/reading/mapping").asText());
    assertEquals(0, activate("comma-control-cash", "1", "Ben"), "going back");
    assertFalse(file(again).at("/reading/current").asBoolean());

    JsonNode listed = atlas("mappings", ORGANISATION).json().get("mappings");
    assertEquals("2 false, 1 true", listed.get(0).get("version").asText() + " " + listed.get(0).get("active") + ", "
        + listed.get(1).get("version").asText() + " " + listed.get(1).get("active"));
  }

  @Test
  void aMappingBelongsToOneRegisteredSourceAndRole() throws Exception {
    assertEquals(2, register(mapping("comma", "control-cash")), "its source is not registered");
    sources();
    assertEquals(2, register(mapping("comma", "control-cash", "Fabricated custodian", "Fabricated order system")),
        "the source does not supply this role");
    assertEquals(0, register(mapping("comma", "control-cash")));
    assertEquals(2, register(mapping("comma", "control-positions", "comma-control-positions", "comma-control-cash",
        "\"version\": \"1\"", "\"version\": \"2\"")), "the name is taken by another role");
  }

  @Test
  void aPersonChoosesIfSeveralMappingsFit() throws Exception {
    sources();
    use("comma", "control-cash");
    assertEquals(0, register(mapping("comma", "control-cash", "comma-control-cash", "second-reading")));
    assertEquals(0, activate("second-reading", "1", "Ben"));
    byte[] cash = export("comma", "control-cash");
    Reply unclear = upload("c.csv", cash);
    refused(unclear, 422, "MAPPING_UNCLEAR");
    assertTrue(text(unclear).contains("comma-control-cash, second-reading"), text(unclear));
    refused(upload("c.csv", cash, "producingSystem", "Fabricated order system"), 422, "WRONG_SOURCE");
    refused(upload("c.csv", cash, "mapping", "none"), 422, "UNKNOWN_COLUMNS");
    String id = id(upload("c.csv", cash, "mapping", "second-reading"));
    assertEquals("second-reading/1", file(id).at("/reading/mapping").asText());
  }

  /** Two mappings make two files from one export, and the second would seem to confirm the first. */
  @Test
  void oneExportCannotCheckItself() throws Exception {
    sources();
    use("comma");
    collect("comma");
    // One invented export that has the closing position and, two days apart, the opening one.
    String both = "Statement date,ISIN,Units held,As at,Quantity,Desk\n01/03/2025,US0378331005,110,01/02/2025,100,Invented\n";
    String positions = null;
    String opening = null;
    for (JsonNode p : session().get("places")) {
      positions = p.get("role").asText().equals("CONTROL_POSITIONS") ? p.at("/file/id").asText() : positions;
      opening = p.get("role").asText().equals("OPENING_POSITIONS") ? p.at("/file/id").asText() : opening;
    }
    String control = id(upload("both.csv", both.getBytes(StandardCharsets.UTF_8), "mapping", "comma-control-positions", "replaces", positions));
    String ledger = id(upload("both.csv", both.getBytes(StandardCharsets.UTF_8), "mapping", "comma-opening-positions", "replaces", opening));
    assertEquals(200, state(control, JSON.createObjectNode().put("producingSystem", "Fabricated custodian").put("complete", true)).status());
    assertEquals(200, state(ledger, JSON.createObjectNode().put("producingSystem", "Fabricated order system").put("complete", true)).status());
    JsonNode preview = check().json().get("preview");
    assertFalse(preview.get("accepted").asBoolean());
    assertEquals("NOT_INDEPENDENT", preview.at("/problems/0/code").asText(), preview.toString());
    assertTrue(preview.at("/problems/0/message").asText().contains("same export"), preview.toString());
  }

  @Test
  void anExportThatItsMappingCannotStartOnIsRefused() throws Exception {
    sources();
    use("comma", "control-cash");
    use("comma", "activity");
    Reply r = upload("c.csv", "Ref,Executed,Action,Net\n".getBytes(StandardCharsets.UTF_8));
    refused(r, 400, "BAD_REQUEST");
    assertTrue(text(r).contains("no column"), text(r));
  }

  @Test
  void historyOfMappingsCannotBeChanged() throws Exception {
    sources();
    use("comma", "control-cash");
    id(upload("c.csv", export("comma", "control-cash")));
    try (Connection c = asOwner(); Statement s = c.createStatement()) {
      for (String table : List.of("mapping_version", "mapping_activation", "lineage")) {
        assertThrows(SQLException.class, () -> s.execute("delete from " + table), table);
        assertThrows(SQLException.class, () -> s.execute("truncate " + table + " cascade"), table);
      }
      assertThrows(SQLException.class, () -> s.execute("update lineage set origins = '{2}'"));
      assertThrows(SQLException.class, () -> s.execute("insert into mapping_activation (organisation_id, "
          + "mapping_version_id, edited_by, activated_by, evidence) select organisation_id, id, edited_by, 'ADA', 'x' "
          + "from mapping_version"), "the author");
    }
  }
}
