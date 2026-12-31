package atlas.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Registered sources, and what they say about the checks of a run. */
class SourcesIT extends ApiTestBase {
  private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);

  private void register(String file, String... replacements) throws Exception {
    String text = Files.readString(EXAMPLES.resolve("sources/" + file + ".json"));
    for (int i = 0; i < replacements.length; i += 2) {
      assertTrue(text.contains(replacements[i]), text);
      text = text.replace(replacements[i], replacements[i + 1]);
    }
    Path changed = Files.writeString(made.resolve("source.json"), text);
    assertEquals(0, atlas("register-source", ORGANISATION, changed.toString(), "Ada").exit());
  }

  private void confirm(String source, String version, LocalDate until) throws Exception {
    assertEquals(0, atlas("confirm-source", ORGANISATION, source, version, "Contract 12", until.toString(), "Ben").exit());
  }

  private void registerBoth() throws Exception {
    register("order-system");
    register("custodian");
    confirm("Fabricated order system", "1", TODAY.plusMonths(6));
    confirm("fabricated CUSTODIAN", "1", TODAY.plusMonths(12));
  }

  /** Check, level and level now. */
  private List<String> levels(String run) throws Exception {
    List<String> all = new ArrayList<>();
    for (JsonNode s : analyst.get(runPath(run)).json().get("independence")) {
      all.add(s.get("check").asText() + " " + s.get("level").asText()
          + (s.path("levelNow").isTextual() ? " " + s.get("levelNow").asText() : ""));
    }
    return all;
  }

  @Test
  void aRunKeepsItsLevelAndShowsWhenItHasChanged() throws Exception {
    String before = calculated(dir);
    assertEquals(List.of("UNITS UNKNOWN", "CASH UNKNOWN", "EXTERNAL_VALUATION MISSING"), levels(before));
    byte[] report = analyst.get(runPath(before) + "/report").body();

    registerBoth();
    assertEquals(List.of("UNITS UNKNOWN INDEPENDENT", "CASH UNKNOWN INDEPENDENT", "EXTERNAL_VALUATION MISSING"),
        levels(before));
    String after = calculated(nextDay);
    assertEquals(List.of("UNITS INDEPENDENT", "CASH INDEPENDENT", "EXTERNAL_VALUATION MISSING"), levels(after));
    assertEquals("Confirmed until " + TODAY.plusMonths(6),
        analyst.get(runPath(after)).json().get("independence").get(0).get("reason").asText());

    // A new version has to be confirmed again, and here it admits a connection.
    register("custodian", "\"version\": \"1\"", "\"version\": \"2\"", "Example custodian bank", "Example manager");
    assertEquals(List.of("UNITS INDEPENDENT SAME_PARTY", "CASH INDEPENDENT SAME_PARTY", "EXTERNAL_VALUATION MISSING"),
        levels(after));
    assertArrayEquals(report, analyst.get(runPath(before) + "/report").body());
    assertEquals("SOUND", atlas("verify").json().get("status").asText());
  }

  @Test
  void theReviewerDecidesOnTheLevelOfThatMoment() throws Exception {
    grant("rita", "REVIEWER");
    Session reviewer = new Session("rita");
    registerBoth();
    String path = runPath(calculated(dir));
    assertEquals(201, decide(analyst, path, version(analyst, path), "SUBMIT", List.of(), null).status());
    String seen = version(reviewer, path);

    confirm("Fabricated custodian", "1", TODAY); // Ended early. It still holds today.
    assertEquals(seen, version(reviewer, path));
    sql("alter table source_confirmation disable trigger append_only; update source_confirmation set valid_until = "
        + "current_date - 2; alter table source_confirmation enable trigger append_only");
    refused(412, "REVIEW_CHANGED", decide(reviewer, path, seen, "APPROVE", List.of("x1"), "Fine"));
    assertEquals(201, decide(reviewer, path, version(reviewer, path), "APPROVE", List.of("x1"), "Seen").status());

    Reply published = reviewer.send(path + "/publications", key(), version(reviewer, path), Map.of());
    assertEquals(201, published.status());
    String base = path + "/publications/" + published.json().get("id").asText();
    JsonNode units = reviewer.get(base + "/report.json").json().get("independence").get("units");
    assertEquals("INDEPENDENT", units.get("when_calculated").get("level").asText());
    assertEquals("UNKNOWN", units.get("when_published").get("level").asText());
    String page = new String(reviewer.get(base + "/report.html").body(), StandardCharsets.UTF_8);
    assertTrue(page.contains("Independent. Confirmed until " + TODAY.plusMonths(6)
        + ". When published: Independence is not confirmed. The confirmation of Fabricated "), page);

    byte[] bytes = reviewer.get(base + "/report.json").body();
    confirm("Fabricated custodian", "1", TODAY.plusDays(3));
    confirm("Fabricated order system", "1", TODAY.plusDays(3));
    assertArrayEquals(bytes, reviewer.get(base + "/report.json").body());
  }

  @Test
  void onePersonCannotConfirmTheirOwnDeclaration() throws Exception {
    register("custodian");
    String[] confirm = {"confirm-source", ORGANISATION, "Fabricated custodian", "1", "Contract 12", TODAY.toString(), "ADA"};
    assertEquals("Somebody else has to confirm what this person declared", refused(confirm));
    assertThrows(SQLException.class, () -> sql("insert into source_confirmation (organisation_id, source_version_id, "
        + "declared_by, confirmed_by, evidence, valid_until) select organisation_id, id, declared_by, 'ada', 'x', "
        + "current_date from source_version"));
    confirm[6] = "Ben";
    for (LocalDate until : List.of(TODAY.minusDays(1), TODAY.plusMonths(12).plusDays(1))) {
      confirm[5] = until.toString();
      assertEquals("A confirmation ends today at the earliest and in 12 months at the latest", refused(confirm));
    }
    confirm[5] = TODAY.toString();
    confirm[3] = "2";
    assertEquals("This version of the source is not registered", refused(confirm));
    assertTrue(atlas("sources", ORGANISATION).json().get("sources").get(0).get("confirmed_by").isNull());
  }

  @Test
  void aVersionNeverChanges() throws Exception {
    register("custodian");
    register("custodian");
    assertEquals(1, count("source_version"));
    Path other = Files.writeString(made.resolve("other.json"),
        Files.readString(EXAMPLES.resolve("sources/custodian.json")).replace("custody ledger", "other ledger"));
    assertEquals("This version is registered with different content. Give the change a new version",
        refused("register-source", ORGANISATION, other.toString(), "Ada"));
    register("custodian", "\"version\": \"1\"", "\"version\": \"2\"", "Fabricated custodian", "FABRICATED Custodian");
    assertEquals(1, count("source"));
    JsonNode listed = atlas("sources", ORGANISATION).json().get("sources");
    assertEquals(1, listed.size());
    assertEquals("2", listed.get(0).get("version").asText());
    for (String table : List.of("source", "source_version")) {
      assertThrows(SQLException.class, () -> sql("delete from " + table), table);
    }
    assertEquals("This organisation is not registered", refused("sources", "Nobody"));
  }

  @Test
  void aRunFromBeforeSourcesCouldBeRegisteredSaysNothing() throws Exception {
    String run = calculated(dir);
    sql("alter table run_independence disable trigger append_only; delete from run_independence");
    registerBoth();
    assertEquals(List.of(), levels(run));
    String html = "/publications/" + publish(run) + "/report.html";
    assertFalse(new String(analyst.get(runPath(run) + html).body(), StandardCharsets.UTF_8)
        .contains("What the checks rest on"));
  }

  /** The message of a command that was refused. */
  private String refused(String... command) throws Exception {
    Outcome r = atlas(command);
    assertEquals(2, r.exit(), r.text());
    return r.json().get("reason").asText();
  }
}
