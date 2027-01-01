package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Collects the files of one session in the browser's way, also in another layout. */
abstract class SessionTestBase extends ApiTestBase {
  static final Path LAYOUTS = EXAMPLES.resolve("layouts");
  static final List<String> NAMES =
      List.of("activity", "opening-positions", "opening-cash", "control-positions", "control-cash");
  static final String FRIDAY = "2025-01-03";

  String path() {
    return "/v1/books/" + bookId + "/workspaces/" + FRIDAY;
  }

  static String text(Reply r) {
    return new String(r.body(), StandardCharsets.UTF_8);
  }

  Reply upload(String name, byte[] content, String... fields) throws Exception {
    String boundary = "atlas-" + key();
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name
        + "\"\r\nContent-Type: text/csv\r\n\r\n").getBytes(StandardCharsets.UTF_8));
    body.writeBytes(content);
    String query = "";
    for (int i = 0; i < fields.length; i += 2) {
      if (List.of("role", "roleSession", "replaces").contains(fields[i])) {
        query += (query.isEmpty() ? "?" : "&") + fields[i] + "=" + fields[i + 1];
      } else {
        body.writeBytes(("\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + fields[i]
            + "\"\r\n\r\n" + fields[i + 1]).getBytes(StandardCharsets.UTF_8));
      }
    }
    body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
    return operations.send(operations.mutation(path() + "/files" + query, key())
        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
        .POST(BodyPublishers.ofByteArray(body.toByteArray())));
  }

  static String id(Reply r) {
    assertEquals(201, r.status(), () -> text(r));
    return r.json().get("fileId").asText();
  }

  static void refused(Reply r, int status, String code) {
    assertEquals(status, r.status(), () -> text(r));
    assertEquals(code, r.json().get("code").asText());
  }

  byte[] export(String layout, String name, String... replacements) throws Exception {
    String text = Files.readString(LAYOUTS.resolve(layout + "/" + name + ".csv"));
    for (int i = 0; i < replacements.length; i += 2) {
      assertTrue(text.contains(replacements[i]), text);
      text = text.replace(replacements[i], replacements[i + 1]);
    }
    return text.getBytes(StandardCharsets.UTF_8);
  }

  void sources() throws Exception {
    for (String s : List.of("order-system", "custodian")) {
      assertEquals(0, atlas("register-source", ORGANISATION, EXAMPLES.resolve("sources/" + s + ".json").toString(), "Ada").exit());
    }
  }

  Path mapping(String layout, String name, String... replacements) throws Exception {
    String text = Files.readString(LAYOUTS.resolve(layout + "/" + name + ".mapping.json"));
    for (int i = 0; i < replacements.length; i += 2) {
      assertTrue(text.contains(replacements[i]), text);
      text = text.replace(replacements[i], replacements[i + 1]);
    }
    return Files.writeString(made.resolve("mapping.json"), text);
  }

  int register(Path file) throws Exception {
    return atlas("register-mapping", ORGANISATION, file.toString(), "Ada").exit();
  }

  int activate(String name, String version, String person) throws Exception {
    return atlas("activate-mapping", ORGANISATION, name, version, "Invented sample, note 4", person).exit();
  }

  void use(String layout, String... names) throws Exception {
    for (String n : names.length == 0 ? NAMES.toArray(String[]::new) : names) {
      assertEquals(0, register(mapping(layout, n)));
      assertEquals(0, activate(layout + "-" + n, "1", "Ben"));
    }
  }

  JsonNode session() throws Exception {
    return operations.get(path()).json();
  }

  JsonNode file(String id) throws Exception {
    for (JsonNode p : session().get("places")) {
      if (p.path("file").path("id").asText().equals(id)) {
        return p.get("file");
      }
    }
    throw new AssertionError(id);
  }

  Reply state(String id, ObjectNode body) throws Exception {
    HttpRequest.Builder r = operations.mutation(path() + "/files/" + id, null).header("Content-Type", "application/json")
        .header("If-Match", session().get("version").asText());
    return operations.send(r.PUT(BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))));
  }

  static ObjectNode stated(JsonNode batch) {
    return JSON.createObjectNode().put("producingSystem", batch.get("producing_system").asText())
        .put("exportId", batch.get("export_id").asText()).put("exportedAt", batch.get("exported_at").asText())
        .put("rowCount", batch.get("row_count").asInt()).put("complete", true);
  }

  /** The whole session, with the files named above in the given layout and the rest as they are. */
  void collect(String layout) throws Exception {
    for (JsonNode b : JSON.readTree(EXAMPLES.resolve("batches/manifest.json").toFile()).get("batches")) {
      String name = b.get("file").asText().replace(".csv", "");
      boolean other = layout != null && NAMES.contains(name);
      String id = id(other ? upload("Download " + name + ".csv", export(layout, name))
          : upload(name + ".csv", Files.readAllBytes(EXAMPLES.resolve("batches/" + name + ".csv"))));
      assertEquals(other ? b.get("producing_system").asText() : "", file(id).path("producingSystem").asText(""));
      Reply stated = state(id, stated(b));
      assertEquals(200, stated.status(), () -> text(stated));
    }
  }

  Reply check() throws Exception {
    return operations.send(path() + "/checks", key(), session().get("version").asText(), Map.of());
  }

  String imported() throws Exception {
    Reply checked = check();
    assertEquals(200, checked.status(), () -> text(checked));
    assertTrue(checked.json().at("/preview/accepted").asBoolean(), () -> text(checked));
    Reply r = operations.send(path() + "/confirmations", key(), checked.json().get("version").asText(), Map.of("reason", "Test"));
    assertEquals(201, r.status(), () -> text(r));
    return r.json().get("manifestId").asText();
  }

  String calculatedImport(String manifest) throws Exception {
    JsonNode i = analyst.get("/v1/books/" + bookId + "/manifests/" + manifest).json();
    String run = accepted(analyst.submit(key(), JSON.createObjectNode().put("manifestId", manifest)
        .put("openingDate", i.get("openingDate").asText()).put("closingDate", i.get("closingDate").asText())
        .put("knowledgeCutoff", i.get("knowledgeCutoff").asText()).put("bookRevision", bookRevision())));
    finished(run);
    return run;
  }

  ObjectNode figures(String run) throws Exception {
    ObjectNode report = (ObjectNode) analyst.get(runPath(run) + "/report").json();
    report.remove(List.of("input_sha256", "inputs", "knowledge_cutoff", "manifest_sha256", "build_version"));
    return report;
  }
}
