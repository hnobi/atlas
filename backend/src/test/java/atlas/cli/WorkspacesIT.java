package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** The files of a session are collected one by one, and Atlas writes the manifest from what people state. */
class WorkspacesIT extends ApiTestBase {
  private static final String FRIDAY = "2025-01-03";

  private String path(String session) {
    return "/v1/books/" + bookId + "/workspaces/" + session;
  }

  private Reply upload(Session who, String key, String session, String name, byte[] content, String... fields)
      throws Exception {
    String boundary = "atlas-" + key();
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name
        + "\"\r\nContent-Type: text/csv\r\n\r\n").getBytes(StandardCharsets.UTF_8));
    body.writeBytes(content);
    for (int i = 0; i < fields.length; i += 2) {
      body.writeBytes(("\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + fields[i] + "\"\r\n\r\n"
          + fields[i + 1]).getBytes(StandardCharsets.UTF_8));
    }
    body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
    return who.send(who.mutation(path(session) + "/files", key)
        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
        .POST(BodyPublishers.ofByteArray(body.toByteArray())));
  }

  private Reply add(Path file, String... fields) throws Exception {
    return upload(operations, key(), FRIDAY, file.getFileName().toString(), Files.readAllBytes(file), fields);
  }

  private static String id(Reply r) {
    assertEquals(201, r.status(), () -> new String(r.body(), StandardCharsets.UTF_8));
    return r.json().get("fileId").asText();
  }

  private Reply change(String method, String path, String version, Object body) throws Exception {
    return change(operations, method, path, version, body);
  }

  private Reply change(Session who, String method, String path, String version, Object body) throws Exception {
    HttpRequest.Builder r = who.mutation(path, null).header("Content-Type", "application/json");
    if (version != null) {
      r.header("If-Match", version);
    }
    return who.send(r.method(method,
        body == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))));
  }

  private JsonNode session(String session) throws Exception {
    Reply r = operations.get(path(session));
    assertEquals(200, r.status(), () -> new String(r.body(), StandardCharsets.UTF_8));
    assertEquals(r.json().get("version").asText(), r.raw().headers().firstValue("ETag").orElseThrow());
    return r.json();
  }

  private String version() throws Exception {
    return session(FRIDAY).get("version").asText();
  }

  /** The ID of the file in a place, or null. */
  private static JsonNode place(JsonNode session, String role, String date) {
    for (JsonNode p : session.get("places")) {
      if (p.get("role").asText().equals(role) && p.get("session").asText().equals(date)) {
        return p.path("file");
      }
    }
    throw new AssertionError(role + " " + date);
  }

  /** Uploads every file of a folder and states what its manifest states. Only the receipt is Atlas's own. */
  private void collect(Path folder) throws Exception {
    JsonNode manifest = JSON.readTree(folder.resolve("manifest.json").toFile());
    String session = manifest.get("closing_session").asText();
    for (JsonNode b : manifest.get("batches")) {
      Path file = folder.resolve(b.get("file").asText());
      String id = id(upload(operations, key(), session, "Export (" + b.get("file").asText() + ")",
          Files.readAllBytes(file), "producingSystem", b.get("producing_system").asText(), "exportedAt",
          b.get("exported_at").asText()));
      Reply stated = change("PUT", path(session) + "/files/" + id, session(session).get("version").asText(),
          stated(b));
      assertEquals(200, stated.status(), () -> new String(stated.body(), StandardCharsets.UTF_8));
    }
  }

  private static ObjectNode stated(JsonNode batch) {
    return JSON.createObjectNode().put("producingSystem", batch.get("producing_system").asText())
        .put("exportId", batch.get("export_id").asText()).put("exportedAt", batch.get("exported_at").asText())
        .put("rowCount", batch.get("row_count").asInt()).put("complete", true);
  }

  private Reply check(String session) throws Exception {
    return operations.send(path(session) + "/checks", key(), session(session).get("version").asText(), Map.of());
  }

  private Reply confirm(String session, String key, String version) throws Exception {
    return operations.send(path(session) + "/confirmations", key, version, Map.of());
  }

  private String calculatedImport(String manifest) throws Exception {
    JsonNode i = analyst.get("/v1/books/" + bookId + "/manifests/" + manifest).json();
    String run = accepted(analyst.submit(key(), JSON.createObjectNode().put("manifestId", manifest)
        .put("openingDate", i.get("openingDate").asText()).put("closingDate", i.get("closingDate").asText())
        .put("knowledgeCutoff", i.get("knowledgeCutoff").asText()).put("bookRevision", bookRevision())));
    finished(run);
    return run;
  }

  /** Everything a report says except what the set was made of and when it was known. */
  private ObjectNode figures(String run) throws Exception {
    ObjectNode report = (ObjectNode) JSON.readTree(analyst.get(runPath(run) + "/report").body());
    report.remove(List.of("input_sha256", "inputs", "knowledge_cutoff", "manifest_sha256", "build_version"));
    return report;
  }

  @Test
  void theExampleIsLoadedWithoutItsManifestAndGivesTheSameFigures() throws Exception {
    String before = calculated(dir); // The old way still works.
    JsonNode empty = session(FRIDAY);
    assertEquals("\"new\"", empty.get("version").asText());
    assertEquals(11, empty.get("places").size());
    assertFalse(empty.get("ready").asBoolean());

    collect(dir);
    JsonNode full = session(FRIDAY);
    assertTrue(full.get("ready").asBoolean());
    assertEquals("Export (activity.csv)", place(full, "ACTIVITY", FRIDAY).get("name").asText());
    Reply checked = check(FRIDAY);
    assertEquals(200, checked.status(), () -> new String(checked.body(), StandardCharsets.UTF_8));
    assertTrue(checked.json().get("preview").get("accepted").asBoolean(), checked.json().toString());
    assertTrue(session(FRIDAY).get("checked").asBoolean());

    String key = key();
    String version = checked.json().get("version").asText();
    Reply confirmed = confirm(FRIDAY, key, version);
    assertEquals(201, confirmed.status(), () -> new String(confirmed.body(), StandardCharsets.UTF_8));
    String manifest = confirmed.json().get("manifestId").asText();
    assertEquals(manifest, confirm(FRIDAY, key, version).json().get("manifestId").asText(), "a retry");
    refused(412, "SESSION_CHANGED", confirm(FRIDAY, key(), version));

    String run = calculatedImport(manifest);
    assertEquals(figures(before), figures(run));
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
    assertEquals("\"new\"", version(), "the session can be collected again");
    assertEquals(JSON.readTree("{\"next\":\"2025-01-06\",\"open\":[]}"),
        operations.get("/v1/books/" + bookId + "/workspaces").json());
  }

  @Test
  void nothingIsStatedOnBehalfOfTheSource() throws Exception {
    id(add(dir.resolve("activity.csv")));
    JsonNode file = place(session(FRIDAY), "ACTIVITY", FRIDAY);
    for (String field : List.of("producingSystem", "exportId", "exportedAt", "rowCount", "arrivedBefore")) {
      assertTrue(file.path(field).isMissingNode() || file.path(field).isNull(), field);
    }
    assertFalse(file.get("complete").asBoolean());
    refused(422, "SESSION_INCOMPLETE", check(FRIDAY));

    collectRest();
    String version = version();
    String activity = place(session(FRIDAY), "ACTIVITY", FRIDAY).get("id").asText();
    ObjectNode wrong = JSON.createObjectNode().put("producingSystem", "Fabricated order system")
        .put("exportId", "a").put("exportedAt", "2025-01-04T01:00:00Z").put("rowCount", 3).put("complete", true);
    assertEquals(200, change("PUT", path(FRIDAY) + "/files/" + activity, version, wrong).status());
    JsonNode preview = check(FRIDAY).json().get("preview");
    assertFalse(preview.get("accepted").asBoolean());
    assertEquals("ROW_COUNT_MISMATCH", preview.get("problems").get(0).get("code").asText());
    refused(422, "ROW_COUNT_MISMATCH", confirm(FRIDAY, key(), version()));
    assertEquals(0, count("manifest"));

    assertEquals(200, change("PUT", path(FRIDAY) + "/files/" + activity, version(),
        wrong.put("rowCount", 2).put("complete", false)).status());
    refused(422, "SESSION_INCOMPLETE", check(FRIDAY));
  }

  /** A source that says nothing: a person answers for each file, and a reviewer sees what is missing. */
  @Test
  void whatASourceDoesNotStateStaysUnstatedUpToThePublishedReport() throws Exception {
    JsonNode batches = JSON.readTree(dir.resolve("manifest.json").toFile()).get("batches");
    for (JsonNode b : batches) {
      String id = id(add(dir.resolve(b.get("file").asText()), "producingSystem", b.get("producing_system").asText()));
      String file = path(FRIDAY) + "/files/" + id;
      Map<String, Object> body = Map.of("producingSystem", b.get("producing_system").asText(), "confirmComplete", true);
      assertEquals(200, change("PUT", file, version(), body).status());
    }
    grant("otto", "OPERATIONS");
    JsonNode cash = place(session(FRIDAY), "CONTROL_CASH", FRIDAY);
    assertEquals("olga", cash.get("completeConfirmedBy").asText());
    String file = path(FRIDAY) + "/files/" + cash.get("id").asText();
    ObjectNode known = JSON.createObjectNode().put("producingSystem", "Fabricated custodian")
        .put("exportedAt", "2025-01-04T01:00:00Z").put("rowCount", 1).put("confirmComplete", true);
    assertEquals(200, change(new Session("otto"), "PUT", file, version(), known).status());
    assertEquals(400, change("PUT", file, version(), known.deepCopy().put("complete", true)).status(), "not both");
    assertEquals("olga", place(session(FRIDAY), "CONTROL_CASH", FRIDAY).get("completeConfirmedBy").asText(),
        "Otto corrected the rest and did not take over her answer");

    JsonNode preview = check(FRIDAY).json().get("preview");
    assertTrue(preview.get("accepted").asBoolean(), preview.toString());
    for (JsonNode b : preview.get("batches")) {
      boolean isCash = b.get("role").asText().equals("CONTROL_CASH");
      assertEquals(isCash, b.hasNonNull("rowsDeclared"), b.toString());
      assertEquals(isCash, b.hasNonNull("exportedAt"));
      assertFalse(b.hasNonNull("exportId"));
      assertFalse(b.get("statedComplete").asBoolean());
      assertTrue(b.hasNonNull("rowsRead"));
    }
    String run = calculatedImport(confirm(FRIDAY, key(), version()).json().get("manifestId").asText());
    JsonNode unstated = analyst.get(runPath(run)).json().get("unstated");
    assertEquals(11, unstated.size());
    for (JsonNode u : unstated) {
      boolean isCash = u.get("role").asText().equals("CONTROL_CASH");
      assertEquals(!isCash, u.get("exportTime").asBoolean());
      assertEquals(!isCash, u.get("rowCount").asBoolean());
      assertEquals("olga", u.get("completeConfirmedBy").asText());
    }
    String publication = publish(run);
    JsonNode report = JSON.readTree(
        analyst.get(runPath(run) + "/publications/" + publication + "/report.json").body());
    JsonNode activity = report.get("inputs").get(3);
    assertTrue(activity.get("exported_at").isNull() && activity.get("rows_declared").isNull());
    assertEquals(2, activity.get("rows_read").asInt());
    String page = new String(analyst.get(runPath(run) + "/publications/" + publication + "/report.html")
        .body(), StandardCharsets.UTF_8);
    assertTrue(page.contains("Not stated") && page.contains("The source did not state when these were exported"), page);
    assertTrue(page.contains("control-cash-2025-01-03.csv is complete according to olga"), page);
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
  }

  @Test
  void aFullyStatedSetLeavesNothingOpenAndOneFromOutsideCannotClaimWhatAtlasSaw() throws Exception {
    collect(dir);
    String manifest = confirm(FRIDAY, key(), check(FRIDAY).json().get("version").asText()).json()
        .get("manifestId").asText();
    assertEquals(0, analyst.get(runPath(calculatedImport(manifest))).json().get("unstated").size());

    byte[] written;
    try (Connection c = asOwner(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(
        "select f.content from manifest m join source_file f on f.sha256 = m.sha256 where m.id = '" + manifest + "'")) {
      r.next();
      written = r.getBytes(1);
    }
    JsonNode root = JSON.readTree(written);
    assertEquals(2, root.get("manifest_version").asInt());
    assertEquals("Export (activity.csv)", root.get("batches").get(3).get("observed").get("name").asText());
    Files.write(dir.resolve("manifest.json"), written);
    refused(422, "INVALID_MANIFEST", operations.preview(dir));
    refused(422, "INVALID_MANIFEST", operations.upload(key(), dir));
    Outcome r = atlas("submit", dir.resolve("manifest.json").toString());
    assertTrue(r.exit() != 0 && r.text().contains("Only Atlas writes"), r.text());
  }

  /** Every file of the example except the activity. */
  private void collectRest() throws Exception {
    JsonNode manifest = JSON.readTree(dir.resolve("manifest.json").toFile());
    for (JsonNode b : manifest.get("batches")) {
      if (!b.get("role").asText().equals("ACTIVITY")) {
        String id = id(add(dir.resolve(b.get("file").asText())));
        assertEquals(200, change("PUT", path(FRIDAY) + "/files/" + id, version(), stated(b)).status());
      }
    }
  }

  @Test
  void aFileHasToFitThisSession() throws Exception {
    refused(422, "UNKNOWN_COLUMNS", upload(operations, key(), FRIDAY, "x.csv", "a,b\n1,2\n".getBytes()));
    refused(422, "WRONG_SESSION", add(nextDay.resolve("control-positions.csv")));
    byte[] empty = "as_of,instrument_id,units\n".getBytes();
    refused(422, "PLACE_UNCLEAR", upload(operations, key(), FRIDAY, "none.csv", empty));
    refused(422, "WRONG_PLACE", add(dir.resolve("control-positions.csv"), "role", "OPENING_POSITIONS", "roleSession",
        "2025-01-02"));
    assertEquals(0, count("raw_file"));
    assertEquals(0, count("workspace"));
    id(upload(operations, key(), FRIDAY, "none.csv", empty, "role", "OPENING_POSITIONS", "roleSession", "2025-01-02"));

    String[] bad = {"2025-01-04", "2030-01-07"}; // A Saturday, and a date the calendar does not cover.
    for (String session : bad) {
      refused(422, "NOT_A_SESSION", operations.get(path(session)));
    }
    assertEquals(400, operations.get(path("friday")).status());
    assertEquals(400, add(dir.resolve("activity.csv"), "exportedAt", "yesterday").status());
    assertEquals(400, add(dir.resolve("activity.csv"), "role", "ACTIVITY").status());
  }

  @Test
  void theSameFileTwiceChangesNothingAndAnotherOneMustNameWhatItReplaces() throws Exception {
    Path file = dir.resolve("activity.csv");
    String key = key();
    String first = id(upload(operations, key, FRIDAY, "activity.csv", Files.readAllBytes(file)));
    String version = version();
    assertEquals(first, id(upload(operations, key, FRIDAY, "activity.csv", Files.readAllBytes(file))), "a retry");
    assertEquals(first, id(add(file)), "the same content");
    assertEquals(version, version());
    assertEquals(1, count("raw_file"));

    byte[] other = Files.readString(file).replace("242", "243").getBytes();
    refused(409, "PLACE_TAKEN", upload(operations, key(), FRIDAY, "activity.csv", other));
    String second = id(upload(operations, key(), FRIDAY, "activity.csv", other, "replaces", first));
    refused(409, "PLACE_TAKEN", upload(operations, key(), FRIDAY, "activity.csv", Files.readAllBytes(file), "replaces",
        first));
    String third = id(add(file, "replaces", second));
    assertTrue(place(session(FRIDAY), "ACTIVITY", FRIDAY).hasNonNull("arrivedBefore"));
    assertEquals(3, count("raw_file"), "what arrived stays");

    assertEquals(200, change("DELETE", path(FRIDAY) + "/files/" + third, version(), null).status());
    assertEquals(3, count("raw_file"));
    assertEquals(0, count("raw_file_use where removed_at is null"));
    refused(404, "NOT_FOUND", change("DELETE", path(FRIDAY) + "/files/" + third, version(), null));
  }

  @Test
  void twoPeopleCannotOverwriteEachOther() throws Exception {
    String file = id(add(dir.resolve("activity.csv")));
    String seen = version();
    id(add(dir.resolve("instruments.csv")));
    refused(412, "SESSION_CHANGED", change("PUT", path(FRIDAY) + "/files/" + file, seen, Map.of("exportId", "a")));
    refused(412, "SESSION_CHANGED", change("DELETE", path(FRIDAY) + "/files/" + file, seen, null));
    refused(412, "SESSION_CHANGED", operations.send(path(FRIDAY) + "/checks", key(), seen, Map.of()));
    assertEquals(428, change("DELETE", path(FRIDAY) + "/files/" + file, null, null).status());

    grant("otto", "OPERATIONS");
    Session otto = new Session("otto");
    List<Callable<Reply>> both = new ArrayList<>();
    for (Session who : List.of(operations, otto)) {
      for (String units : List.of("7", "8", "9")) {
        byte[] content = ("as_of,instrument_id,units\n2025-01-03,US0378331005," + units + "\n").getBytes();
        both.add(() -> upload(who, key(), FRIDAY, who == otto ? "otto.csv" : "olga.csv", content));
      }
    }
    Set<String> stored = new HashSet<>();
    for (Reply r : together(both)) {
      if (r.status() == 201) {
        stored.add(r.json().get("fileId").asText());
      } else {
        refused(409, "PLACE_TAKEN", r);
      }
    }
    assertEquals(1, stored.size(), "the first wins");
    assertEquals(3, count("raw_file"));
  }

  @Test
  void onlyWhatWasCheckedCanBeConfirmed() throws Exception {
    collect(dir);
    refused(409, "NOT_CHECKED", confirm(FRIDAY, key(), version()));
    String checked = check(FRIDAY).json().get("version").asText();
    String file = place(session(FRIDAY), "ACTIONS", FRIDAY).get("id").asText();
    assertEquals(200, change("PUT", path(FRIDAY) + "/files/" + file, checked, Map.of("exportId", "other")).status());
    refused(412, "SESSION_CHANGED", confirm(FRIDAY, key(), checked));
    assertFalse(session(FRIDAY).get("checked").asBoolean());
    assertEquals(0, count("manifest"));
  }

  /** The book changed between the check and the confirmation. */
  @Test
  void aPolicyRegisteredInBetweenHasToBeSeenFirst() throws Exception {
    collect(dir);
    String checked = check(FRIDAY).json().get("version").asText();
    Path policy = Files.writeString(made.resolve("policy.json"), Files.readString(dir.resolve("policy.json"))
        .replace("\"version\": \"1\"", "\"version\": \"2\"").replace("0.75", "0.80")
        .replace("2025-01-01T09:00:00Z", "2025-01-01T10:00:00Z"));
    assertEquals(0, atlas("register-policy", ORGANISATION, BOOK, policy.toString()).exit());
    refused(412, "SESSION_CHANGED", confirm(FRIDAY, key(), checked));
    String again = check(FRIDAY).json().get("version").asText();
    String manifest = confirm(FRIDAY, key(), again).json().get("manifestId").asText();
    assertEquals("CLEAR", analyst.get(runPath(calculatedImport(manifest))).json().get("risk").asText());
  }

  @Test
  void onlyOperationsOfThisBookMayUseIt() throws Exception {
    String file = id(add(dir.resolve("activity.csv")));
    byte[] content = Files.readAllBytes(dir.resolve("instruments.csv"));
    Session stranger = new Session("stranger");
    for (Map.Entry<Session, String> who : Map.of(analyst, "403 ROLE_REQUIRED", stranger, "404 NOT_FOUND").entrySet()) {
      Session s = who.getKey();
      int status = Integer.parseInt(who.getValue().substring(0, 3));
      String code = who.getValue().substring(4);
      refused(status, code, s.get("/v1/books/" + bookId + "/workspaces"));
      refused(status, code, s.get(path(FRIDAY)));
      refused(status, code, upload(s, key(), FRIDAY, "instruments.csv", content));
      refused(status, code, s.send(path(FRIDAY) + "/checks", key(), version(), Map.of()));
      refused(status, code, s.send(path(FRIDAY) + "/confirmations", key(), version(), Map.of()));
      for (String method : List.of("PUT", "DELETE")) {
        refused(status, code, s.send(s.mutation(path(FRIDAY) + "/files/" + file, null).header("If-Match", version())
            .header("Content-Type", "application/json").method(method, BodyPublishers.ofString("{}"))));
      }
    }
    assertEquals(1, count("raw_file"));
  }

  @Test
  void onePersonCannotFillTheDatabase() throws Exception {
    id(add(dir.resolve("activity.csv")));
    sql("insert into raw_file (organisation_id, id, book_id, sha256, name, size_bytes, uploaded_by, received_at) "
        + "select organisation_id, gen_random_uuid(), book_id, sha256, name, 1, uploaded_by, now() - interval '1 hour' "
        + "from raw_file, generate_series(1, 498)");
    id(add(dir.resolve("instruments.csv")));
    refused(429, "TOO_MANY_UPLOADS", add(dir.resolve("actions.csv")));
    grant("otto", "OPERATIONS");
    byte[] actions = Files.readAllBytes(dir.resolve("actions.csv"));
    id(upload(new Session("otto"), key(), FRIDAY, "actions.csv", actions));
    sql("insert into raw_file (organisation_id, id, book_id, sha256, name, size_bytes, uploaded_by, received_at) select "
        + "organisation_id, gen_random_uuid(), book_id, sha256, name, 524288000, 'otto', now() from raw_file limit 1");
    refused(429, "TOO_MANY_UPLOADS", upload(new Session("otto"), key(), FRIDAY, "opening-cash.csv",
        Files.readAllBytes(dir.resolve("opening-cash.csv"))));
  }

  @Test
  void whatWasConfirmedNeverChanges() throws Exception {
    collect(dir);
    confirm(FRIDAY, key(), check(FRIDAY).json().get("version").asText());
    assertEquals(1, count("workspace where manifest_id is not null"));
    for (String change : List.of("update workspace set version = 9", "delete from workspace",
        "update raw_file_use set row_count = 9", "delete from raw_file_use", "delete from raw_file",
        "update raw_file set name = 'x'", "truncate raw_file_use", "insert into raw_file_use (organisation_id, "
            + "workspace_id, role, session, raw_file_id) select organisation_id, workspace_id, 'FX', '2025-01-09', "
            + "raw_file_id from raw_file_use limit 1")) {
      assertThrows(SQLException.class, () -> sql(change), change);
    }
  }

  @Test
  void anUploadBrokenOffStoresNothing() throws Exception {
    byte[] start = ("--x\r\nContent-Disposition: form-data; name=\"file\"; filename=\"activity.csv\"\r\n\r\n"
        + Files.readString(dir.resolve("activity.csv"))).getBytes();
    HttpRequest.Builder request = operations.mutation(path(FRIDAY) + "/files", key())
        .header("Content-Type", "multipart/form-data; boundary=x");
    assertEquals(400, operations.send(request.POST(BodyPublishers.ofByteArray(start))).status(), "no end");

    InputStream broken = new InputStream() {
      @Override
      public int read() throws IOException {
        throw new IOException("The connection is lost");
      }
    };
    assertThrows(IOException.class, () -> operations.send(request.POST(BodyPublishers.ofInputStream(
        () -> new SequenceInputStream(new ByteArrayInputStream(start), broken)))));
    assertEquals(0, count("raw_file"));
    assertEquals(REGISTERED, count("source_file"));
  }
}
