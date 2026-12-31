package atlas.application;

import static atlas.domain.InvalidInputException.require;

import atlas.ingestion.RunManifest;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/** Runs sessions in the order given. Every session is reported, including those after a failure. */
public final class Replay {
  private static final ObjectMapper JSON = new ObjectMapper();

  private Replay() {}

  /** The combined report, with the outcome of the worst session. */
  public record Result(Outcome outcome, ObjectNode report) {}

  public static Result run(Method method, List<Path> manifests, Consumer<String> digests) {
    List<BatchSession> sessions = new ArrayList<>();
    for (Path manifest : manifests) {
      BatchSession session = BatchSession.run(method, manifest, digests);
      sessions.add(sessions.isEmpty() ? session : session.after(sessions.getLast()));
    }
    requireOneBook(sessions);

    Outcome worst = sessions.stream().map(BatchSession::outcome).max(Comparator.naturalOrder()).orElseThrow();
    ObjectNode root = JSON.createObjectNode();
    root.put("status", worst.status());
    root.put("sessions_requested", sessions.size());
    root.put("sessions_ready", sessions.stream().filter(s -> s.outcome() == Outcome.READY).count());
    ArrayNode reports = root.putArray("sessions");
    for (int i = 0; i < sessions.size(); i++) {
      reports.addObject().put("manifest", manifests.get(i).toString()).set("report", sessions.get(i).report());
    }
    return new Result(worst, root);
  }

  private static void requireOneBook(List<BatchSession> sessions) {
    List<RunManifest> manifests =
        sessions.stream().filter(s -> s.set() != null).map(s -> s.set().manifest()).toList();
    long books = manifests.stream().map(m -> List.of(m.organisation(), m.book())).distinct().count();
    require(books <= 1, "The manifests belong to different books");
  }
}
