package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Mappings that are written and activated through the API instead of the command line. */
class MappingPagesIT extends ApiTestBase {
  private static final String CASH = "comma-control-cash";
  private Session oscar;
  private String mappings;

  @BeforeEach
  void people() throws Exception {
    grant("oscar", "OPERATIONS");
    oscar = new Session("oscar");
    mappings = "/v1/books/" + bookId + "/mappings";
    for (String s : List.of("order-system", "custodian")) {
      assertEquals(0, atlas("register-source", ORGANISATION, EXAMPLES.resolve("sources/" + s + ".json").toString(), "Ada").exit());
    }
  }

  private static String example(String file, String... replacements) throws Exception {
    String text = Files.readString(EXAMPLES.resolve("layouts/comma/" + file));
    for (int i = 0; i < replacements.length; i += 2) {
      assertTrue(text.contains(replacements[i]), text);
      text = text.replace(replacements[i], replacements[i + 1]);
    }
    return text;
  }

  private static Reply send(Session who, String path, String file, Map<String, String> fields) throws Exception {
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    body.writeBytes(("--x\r\nContent-Disposition: form-data; name=\"file\"; filename=\"C:\\out\\cash.csv\"\r\n\r\n" + file)
        .getBytes(StandardCharsets.UTF_8));
    fields.forEach((name, value) -> body.writeBytes(("\r\n--x\r\nContent-Disposition: form-data; name=\"" + name
        + "\"\r\n\r\n" + value).getBytes(StandardCharsets.UTF_8)));
    body.writeBytes("\r\n--x--\r\n".getBytes(StandardCharsets.UTF_8));
    return who.send(who.mutation(path, key()).header("Content-Type", "multipart/form-data; boundary=x")
        .POST(BodyPublishers.ofByteArray(body.toByteArray())));
  }

  private Reply test(Session who, String definition, String file) throws Exception {
    return send(who, mappings + "/tests", file, Map.of("definition", definition));
  }

  private Reply save(Session who, String definition) throws Exception {
    return who.send(mappings, key(), null, Map.of("definition", definition));
  }

  private Reply activate(Session who, String version, String replaces, String file) throws Exception {
    return send(who, mappings + "/" + CASH + "/" + version + "/activations" + (replaces == null ? "" : "?replaces=" + replaces),
        file, Map.of("evidence", "Invented sample, note 4"));
  }

  private JsonNode version(String version) throws Exception {
    for (JsonNode v : operations.get(mappings).json().get("items")) {
      if (v.get("name").asText().equals(CASH) && v.get("version").asText().equals(version)) {
        return v;
      }
    }
    throw new AssertionError(version);
  }

  @Test
  void onePersonWritesAnotherActivatesAndTheSessionUsesIt() throws Exception {
    String definition = example("control-cash.mapping.json");
    Reply saved = save(operations, definition);
    assertEquals(201, saved.status(), () -> new String(saved.body(), StandardCharsets.UTF_8));
    assertEquals("olga", saved.json().get("editedBy").asText());
    assertFalse(saved.json().get("active").asBoolean());
    assertEquals(201, save(operations, definition).status(), "the same again");
    assertEquals(1, operations.get(mappings).json().get("items").size());
    assertEquals(definition, oscar.get(mappings + "/" + CASH + "/1").json().get("definition").asText());
    refused(409, "VERSION_TAKEN", save(oscar, definition + " "));
    refused(404, "NOT_FOUND", operations.get(mappings + "/" + CASH + "/2"));

    String file = example("control-cash.csv");
    refused(403, "SAME_PERSON", activate(operations, "1", null, file));
    Reply active = activate(oscar, "1", null, file);
    assertEquals(201, active.status(), () -> new String(active.body(), StandardCharsets.UTF_8));
    String evidence = active.json().get("evidence").asText();
    assertTrue(evidence.startsWith("Invented sample, note 4\nTested with cash.csv, SHA-256 "
        + atlas.ingestion.SourceFile.of(file.getBytes(StandardCharsets.UTF_8)).sha256() + ", "), evidence);
    assertEquals(201, activate(oscar, "1", null, file).status(), "the first answer was lost");
    assertEquals(active.json(), version("1"));

    Reply added = send(operations, "/v1/books/" + bookId + "/workspaces/2025-01-03/files", file, Map.of());
    assertEquals(201, added.status(), () -> new String(added.body(), StandardCharsets.UTF_8));
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
  }

  @Test
  void aVersionInUseStaysUntilTheNextOneIsActivatedAndNobodyOverrulesUnseen() throws Exception {
    String file = example("control-cash.csv");
    String[] next = {"\"version\": \"1\"", "\"version\": \"2\""};
    save(operations, example("control-cash.mapping.json"));
    assertEquals(201, activate(oscar, "1", null, file).status());
    assertEquals(201, save(operations, example("control-cash.mapping.json", next)).status());
    assertTrue(version("1").get("active").asBoolean());
    refused(412, "MAPPING_CHANGED", activate(oscar, "2", null, file));
    assertEquals(201, activate(oscar, "2", "1", file).status());
    assertFalse(version("1").get("active").asBoolean());
    refused(412, "MAPPING_CHANGED", activate(oscar, "1", "1", file));
    assertEquals(201, activate(oscar, "1", "2", file).status(), "going back");
  }

  @Test
  void aMappingThatCannotReadTheSampleIsNotActivated() throws Exception {
    save(operations, example("control-cash.mapping.json"));
    String file = example("control-cash.csv");
    String header = file.substring(0, file.indexOf('\n') + 1);
    refused(422, "TEST_FAILED", activate(oscar, "1", null, header));
    refused(422, "TEST_FAILED", activate(oscar, "1", null, "Other,Columns\n1,2\n"));
    refused(422, "TEST_FAILED", activate(oscar, "1", null, file + "x,y\n"));
    assertNull(version("1").get("activatedBy"));
    Reply unfounded = send(oscar, mappings + "/" + CASH + "/1/activations", file, Map.of("evidence", " "));
    refused(400, "BAD_REQUEST", unfounded);
  }

  @Test
  void anUnfinishedMappingShowsTheExportAndWhatIsMissing() throws Exception {
    String file = example("activity.csv");
    Reply format = test(operations, "{\"format\": {\"delimiter\": \",\", \"encoding\": \"UTF-8\", \"header_row\": 1, \"decimal\": \".\"}}", file);
    assertEquals(200, format.status(), () -> new String(format.body(), StandardCharsets.UTF_8));
    JsonNode action = null;
    for (JsonNode c : format.json().get("columns")) {
      action = c.get("name").asText().equals("Action") ? c : action;
    }
    assertTrue(action.get("values").toString().contains("BUY") && !action.get("more").asBoolean(), action.toString());
    assertNull(format.json().get("reading"));
    assertTrue(format.json().has("problem"));
    refused(400, "BAD_REQUEST", test(operations, "{}", file));
    refused(400, "BAD_REQUEST", test(operations, "not json", file));

    JsonNode whole = test(operations, example("activity.mapping.json"), file).json();
    assertNull(whole.get("problem"));
    assertEquals(0, whole.get("reading").get("rowsRejected").asInt());
    JsonNode gap = test(operations, example("activity.mapping.json", "\"BUY\"", "\"Spin-off\""), file).json();
    assertTrue(gap.get("reading").get("rowsRejected").asInt() > 0);
    StringBuilder many = new StringBuilder("A\n");
    for (int i = 0; i < 60; i++) {
      many.append("v").append(i).append('\n');
    }
    JsonNode column = test(operations, "{\"format\": {\"delimiter\": \",\", \"encoding\": \"UTF-8\", \"header_row\": 1, \"decimal\": \".\"}}", many.toString()).json().get("columns").get(0);
    assertEquals(50, column.get("values").size());
    assertTrue(column.get("more").asBoolean());
    assertEquals(0, operations.get(mappings).json().get("items").size(), "testing stores nothing");
  }

  /** A mapping reads the files of every book, so the role on one of them must not be enough. */
  @Test
  void changingNeedsTheRoleOnEveryBookOfTheOrganisation() throws Exception {
    String definition = example("control-cash.mapping.json");
    String file = example("control-cash.csv");
    for (Reply r : List.of(analyst.get(mappings), analyst.get(mappings + "/" + CASH + "/1"), test(analyst, definition, file),
        save(analyst, definition), activate(analyst, "1", null, file))) {
      refused(403, "ROLE_REQUIRED", r);
    }
    String other = mappings.replace(bookId, java.util.UUID.randomUUID().toString());
    refused(404, "NOT_FOUND", operations.get(other));
    assertEquals(201, save(operations, definition).status());
    assertTrue(oscar.get(mappings).json().get("mayChange").asBoolean());

    assertEquals(0, atlas("register", ORGANISATION, "Second book").exit());
    assertFalse(oscar.get(mappings).json().get("mayChange").asBoolean());
    assertEquals(200, oscar.get(mappings + "/" + CASH + "/1").status(), "looking is allowed");
    refused(403, "ALL_BOOKS_REQUIRED", activate(oscar, "1", null, file));
    refused(403, "ALL_BOOKS_REQUIRED", save(operations, example("control-cash.mapping.json", "\"version\": \"1\"", "\"version\": \"2\"")));
    assertEquals(0, atlas("grant", ORGANISATION, "Second book", "oscar", "ANALYST").exit());
    refused(403, "ALL_BOOKS_REQUIRED", activate(oscar, "1", null, file));
    assertEquals(0, atlas("grant", ORGANISATION, "Second book", "oscar", "OPERATIONS").exit());
    assertEquals(0, atlas("register", "Another organisation", "Elsewhere").exit());
    assertEquals(201, activate(oscar, "1", null, file).status());
  }

  @Test
  void twoPeopleAtOnceCannotSaveTheSameVersionOrActivateUnseen() throws Exception {
    String definition = example("control-cash.mapping.json");
    String changed = example("control-cash.mapping.json", "\"detect\"", " \"detect\"");
    List<Callable<Integer>> saves = List.of(() -> save(operations, definition).status(), () -> save(oscar, changed).status());
    assertEquals(List.of(201, 409), together(saves).stream().sorted().toList());

    for (String v : List.of("2", "3")) {
      assertEquals(201, save(operations, example("control-cash.mapping.json", "\"version\": \"1\"", "\"version\": \"" + v + "\"")).status());
    }
    grant("otto", "OPERATIONS");
    Session otto = new Session("otto");
    String file = example("control-cash.csv");
    List<Callable<Integer>> both = new ArrayList<>();
    both.add(() -> activate(oscar, "2", null, file).status());
    both.add(() -> activate(otto, "3", null, file).status());
    assertEquals(List.of(201, 412), together(both).stream().sorted().toList());
  }

  @Test
  void onePersonCannotFillTheDatabaseWithVersions() throws Exception {
    for (int i = 1; i <= 100; i++) {
      assertEquals(201, save(operations, example("control-cash.mapping.json", "\"version\": \"1\"", "\"version\": \"" + i + "\"")).status());
    }
    refused(429, "TOO_MANY_VERSIONS", save(operations, example("control-cash.mapping.json", "\"version\": \"1\"", "\"version\": \"101\"")));
    assertEquals(201, save(oscar, example("control-cash.mapping.json", "\"version\": \"1\"", "\"version\": \"101\"")).status());
  }
}
