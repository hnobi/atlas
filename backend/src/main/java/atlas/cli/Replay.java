package atlas.cli;

import static atlas.domain.InvalidInputException.require;

import atlas.ingestion.RunManifest;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

/** Runs sessions in the order given. Every session is reported, including those after a failure. */
final class Replay {
  private static final ObjectMapper JSON = new ObjectMapper();

  private Replay() {}

  static int run(List<String> names, PrintStream out, PrintStream err) {
    List<BatchSession> sessions = new ArrayList<>();
    for (String name : names) {
      BatchSession session = BatchSession.run(name, err);
      sessions.add(sessions.isEmpty() ? session : session.after(sessions.getLast()));
    }
    requireOneBook(sessions);

    int exit = sessions.stream().mapToInt(BatchSession::exitCode).max().orElseThrow();
    ObjectNode root = JSON.createObjectNode();
    root.put("status", switch (exit) {
      case Main.READY -> "READY_FOR_REVIEW";
      case Main.BLOCKED -> "BLOCKED";
      default -> "INVALID";
    });
    root.put("sessions_requested", sessions.size());
    root.put("sessions_ready", sessions.stream().filter(s -> s.exitCode() == Main.READY).count());
    ArrayNode reports = root.putArray("sessions");
    for (int i = 0; i < sessions.size(); i++) {
      reports.addObject().put("manifest", names.get(i)).set("report", sessions.get(i).report());
    }
    out.print(ReportWriter.render(root));
    return exit;
  }

  private static void requireOneBook(List<BatchSession> sessions) {
    List<RunManifest> manifests =
        sessions.stream().filter(s -> s.set() != null).map(s -> s.set().manifest()).toList();
    long books = manifests.stream().map(m -> List.of(m.organisation(), m.book())).distinct().count();
    require(books <= 1, "The manifests belong to different books");
  }
}
