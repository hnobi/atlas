package atlas.cli;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.Alerts;
import atlas.adapters.Database;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.Result;
import atlas.adapters.ScheduleStore.Health;
import atlas.adapters.http.Server;
import atlas.application.BookRole;
import atlas.application.BookService;
import atlas.application.Build;
import atlas.application.RunService;
import atlas.application.ScheduleService;
import atlas.application.ScheduleService.Verified;
import atlas.domain.InvalidInputException;
import atlas.ingestion.SourceFile;
import atlas.report.ReportWriter;
import atlas.report.ValidationWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintStream;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** The commands that need a database. */
final class StoreCommands {
  static final Set<String> NAMES = Set.of(
      "migrate", "register", "register-policy", "register-calendar", "submit", "work", "show", "history", "recheck", "grant", "revoke", "serve",
      "schedule", "unschedule", "check", "status", "verify");
  static final String USAGE = "Stored runs: atlas migrate, register <organisation> <book>,"
      + " register-policy <organisation> <book> <policy.json>,"
      + " register-calendar <organisation> <book> <calendar.json>, submit <manifest.json>,"
      + " work, show <run>, history <organisation> <book>, recheck <run>,"
      + " grant or revoke <organisation> <book> <subject> <role>, serve,"
      + " schedule <organisation> <book> <calendar.json> <first session> <deadline after close, such as PT6H> <inbox>,"
      + " unschedule <organisation> <book>, check, status, or verify";
  private static final long STALLED_SECONDS = 300;
  private static final ObjectMapper JSON = new ObjectMapper();

  private final Map<String, String> environment;
  private final Database database;
  private final RunService runs;
  private final ScheduleService schedules;
  private final PrintStream out;

  StoreCommands(Map<String, String> environment, PrintStream out) {
    this.environment = environment;
    this.database = Database.from(environment);
    this.runs = new RunService(database);
    this.schedules = new ScheduleService(database, Clock.systemUTC());
    this.out = out;
  }

  int run(String command, List<String> args, Consumer<String> digests) {
    int expected = switch (command) {
      case "migrate", "work", "serve", "check", "status", "verify" -> 0;
      case "schedule" -> 6;
      case "grant", "revoke" -> 4;
      case "register-policy", "register-calendar" -> 3;
      case "register", "history", "unschedule" -> 2;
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
      case "register-policy" -> {
        runs.registerPolicy(args.get(0), args.get(1), Main.path(args.get(2)));
        yield print(status("REGISTERED"));
      }
      case "register-calendar" -> {
        runs.registerCalendar(args.get(0), args.get(1), Main.path(args.get(2)));
        yield print(status("REGISTERED"));
      }
      case "submit" -> submit(args.getFirst(), digests);
      case "work" -> work();
      case "show" -> show(runId(args.getFirst()));
      case "history" -> history(args.get(0), args.get(1));
      case "recheck" -> recheck(runId(args.getFirst()));
      case "grant", "revoke" -> changeGrant(command, args.get(0), args.get(1), args.get(2), role(args.get(3)));
      case "serve" -> serve();
      case "schedule" -> schedule(args);
      case "unschedule" -> {
        schedules.stop(args.get(0), args.get(1));
        yield print(status("UNSCHEDULED"));
      }
      case "check" -> {
        Alerts alerts = Alerts.from(environment);
        schedules.check();
        schedules.announce(alerts);
        yield health();
      }
      case "status" -> health();
      case "verify" -> verify();
      default -> throw new IllegalArgumentException(command);
    };
  }

  private int schedule(List<String> args) {
    LocalDate first;
    Duration deadline;
    try {
      first = LocalDate.parse(args.get(3));
      deadline = Duration.parse(args.get(4));
    } catch (DateTimeParseException e) {
      throw new InvalidInputException("Give the first session as YYYY-MM-DD and the deadline like PT6H");
    }
    schedules.set(args.get(0), args.get(1), SourceFile.read(Main.path(args.get(2))), first, deadline,
        Main.path(args.get(5)));
    return print(status("SCHEDULED"));
  }

  /** Exit 1 if someone has to look, so any monitor that can run a command can watch Atlas. */
  private int health() {
    Health h = schedules.health();
    boolean stalled = h.oldestCheckSeconds() != null && h.oldestCheckSeconds() > STALLED_SECONDS;
    boolean well = h.openIncidents() == 0 && h.unsentAlerts() == 0 && h.failedJobs() == 0
        && h.expiredLeases() == 0 && !stalled;
    print(status(well ? "HEALTHY" : "NEEDS_ATTENTION")
        .put("open_incidents", h.openIncidents())
        .put("unsent_alerts", h.unsentAlerts())
        .put("schedules", h.schedules())
        .put("oldest_check_seconds", h.oldestCheckSeconds())
        .put("schedule_stalled", stalled)
        .put("queued_jobs", h.queuedJobs())
        .put("oldest_queued_seconds", h.oldestQueuedSeconds())
        .put("running_jobs", h.runningJobs())
        .put("expired_leases", h.expiredLeases())
        .put("retried_jobs", h.retriedJobs())
        .put("failed_jobs", h.failedJobs())
        .put("median_latency_seconds_last_day", h.medianLatencySeconds())
        .put("slowest_latency_seconds_last_day", h.slowestLatencySeconds()));
    return well ? Main.READY : Main.BLOCKED;
  }

  private int verify() {
    Verified v = schedules.verify();
    ObjectNode root = status(v.sound() ? "SOUND" : "DAMAGED")
        .put("files_checked", v.stored().files())
        .put("files_damaged", v.stored().damaged())
        .put("runs_recalculated", v.runs())
        .put("latest_import", time(v.stored().latestImport()))
        .put("latest_run", time(v.stored().latestRun()));
    ArrayNode different = root.putArray("runs_that_differ");
    v.unreproducible().forEach(id -> different.add(id.toString()));
    print(root);
    return v.sound() ? Main.READY : Main.BLOCKED;
  }

  private static String time(OffsetDateTime at) {
    return at == null ? null : at.toInstant().toString();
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
          .put("opening_rejected", r.openingRejected())
          .put("rules_replaced", r.rulesReplaced())
          .put("session_removed", r.sessionRemoved())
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
