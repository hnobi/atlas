package atlas.cli;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.Database;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.Result;
import atlas.adapters.http.Server;
import atlas.application.BookRole;
import atlas.application.BookService;
import atlas.application.Build;
import atlas.application.RunService;
import atlas.domain.InvalidInputException;
import atlas.report.ReportWriter;
import atlas.report.ValidationWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** The commands that need a database. */
final class StoreCommands {
  static final Set<String> NAMES = Set.of(
      "migrate", "register", "submit", "work", "show", "history", "recheck", "grant", "revoke", "serve");
  static final String USAGE = "Stored runs: atlas migrate, register <organisation> <book>, submit <manifest.json>,"
      + " work, show <run>, history <organisation> <book>, recheck <run>,"
      + " grant or revoke <organisation> <book> <subject> <role>, or serve";
  private static final ObjectMapper JSON = new ObjectMapper();

  private final Map<String, String> environment;
  private final Database database;
  private final RunService runs;
  private final PrintStream out;

  StoreCommands(Map<String, String> environment, PrintStream out) {
    this.environment = environment;
    this.database = Database.from(environment);
    this.runs = new RunService(database);
    this.out = out;
  }

  int run(String command, List<String> args, Consumer<String> digests) {
    int expected = switch (command) {
      case "migrate", "work", "serve" -> 0;
      case "grant", "revoke" -> 4;
      case "register", "history" -> 2;
      default -> 1;
    };
    require(args.size() == expected, USAGE);
    return switch (command) {
      case "migrate" -> {
        database.migrate();
        yield print(status("MIGRATED"));
      }
      case "register" -> {
        runs.register(args.get(0), args.get(1));
        yield print(status("REGISTERED"));
      }
      case "submit" -> submit(args.getFirst(), digests);
      case "work" -> work();
      case "show" -> show(runId(args.getFirst()));
      case "history" -> history(args.get(0), args.get(1));
      case "recheck" -> recheck(runId(args.getFirst()));
      case "grant", "revoke" -> changeGrant(command, args.get(0), args.get(1), args.get(2), role(args.get(3)));
      case "serve" -> serve();
      default -> throw new IllegalArgumentException(command);
    };
  }

  private int changeGrant(String command, String organisation, String book, String subject, BookRole role) {
    BookService books = new BookService(database);
    boolean done = command.equals("grant")
        ? books.grant(organisation, book, subject, role)
        : books.revoke(organisation, book, subject, role);
    require(done, command.equals("grant") ? "There is no such book" : "There is no such grant");
    return print(status(command.equals("grant") ? "GRANTED" : "REVOKED"));
  }

  private static BookRole role(String name) {
    try {
      return BookRole.valueOf(name);
    } catch (IllegalArgumentException e) {
      throw new InvalidInputException("Role must be one of " + Arrays.toString(BookRole.values()));
    }
  }

  /** Runs until the process is stopped. */
  private int serve() {
    Server server = Server.start(environment);
    print(status("LISTENING").put("url", "http://localhost:" + server.port()));
    out.flush();
    server.awaitClose();
    return Main.READY;
  }

  private int submit(String manifest, Consumer<String> digests) {
    RunService.Submission s = runs.submit(Main.path(manifest), digests);
    if (s.refused() != null) {
      out.print(ValidationWriter.report(s.refused(), s.manifestSha256(), Build.version(), false));
      return Main.INVALID;
    }
    return print(status("ACCEPTED")
        .put("run_id", s.run().runId().toString())
        .put("created", s.created())
        .put("revision", s.run().revision())
        .put("supersedes", text(s.run().supersedes())));
  }

  private int work() {
    ObjectNode root = JSON.createObjectNode();
    ArrayNode completed = root.putArray("completed");
    ArrayNode failed = root.putArray("failed");
    for (RunService.Processed p : runs.work("cli-" + ProcessHandle.current().pid())) {
      ObjectNode node = (p.error() == null ? completed : failed).addObject().put("run_id", p.runId().toString());
      if (p.error() == null) {
        node.put("data_state", p.dataState());
      } else {
        node.put("error", p.error());
      }
    }
    print(root);
    return failed.isEmpty() ? Main.READY : Main.INTERNAL_ERROR;
  }

  /** Prints the stored report byte for byte. */
  private int show(UUID run) {
    Result result = runs.result(run);
    out.print(result.report());
    return switch (result.dataState()) {
      case "READY_FOR_REVIEW" -> Main.READY;
      case "BLOCKED" -> Main.BLOCKED;
      default -> Main.INVALID;
    };
  }

  private int history(String organisation, String book) {
    ObjectNode root = JSON.createObjectNode();
    ArrayNode list = root.putArray("runs");
    for (HistoryEntry r : runs.history(organisation, book)) {
      list.addObject()
          .put("run_id", r.runId().toString())
          .put("opening_session", r.openingSession().toString())
          .put("closing_session", r.closingSession().toString())
          .put("revision", r.revision())
          .put("recorded_at", r.recordedAt().toInstant().toString())
          .put("supersedes", text(r.supersedes()))
          .put("superseded_by", text(r.supersededBy()))
          .put("opened_from", text(r.previousRunId()))
          .put("opening_superseded", r.openingSuperseded())
          .put("job_state", r.jobState())
          .put("data_state", r.dataState())
          .put("risk_state", r.riskState())
          .put("manifest_sha256", r.manifestSha256())
          .put("build_version", r.buildVersion())
          .put("submitted_by", r.submittedBy());
    }
    return print(root);
  }

  private int recheck(UUID run) {
    RunService.Recheck r = runs.recheck(run);
    print(status(r.matches() ? "MATCHES" : "DIFFERS")
        .put("run_id", run.toString())
        .put("stored_report_sha256", r.storedSha256())
        .put("recalculated_report_sha256", r.recalculatedSha256()));
    return r.matches() ? Main.READY : Main.BLOCKED;
  }

  private int print(ObjectNode node) {
    out.print(ReportWriter.render(node));
    return Main.READY;
  }

  private static ObjectNode status(String status) {
    return JSON.createObjectNode().put("status", status);
  }

  private static String text(UUID id) {
    return id == null ? null : id.toString();
  }

  private static UUID runId(String text) {
    try {
      return UUID.fromString(text);
    } catch (IllegalArgumentException e) {
      throw new InvalidInputException("Not a run id");
    }
  }
}
