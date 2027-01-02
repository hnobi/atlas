package atlas.application;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.Database;
import atlas.adapters.MethodStore;
import atlas.adapters.ReferenceStore;
import atlas.adapters.RunStore;
import atlas.adapters.RunStore.BookKey;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.domain.InvalidInputException;
import atlas.domain.TradingCalendar;
import atlas.ingestion.Problem;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Lets a book use a newer method from a session on, and shows beforehand what it would say about past sessions. */
public final class MethodSwitch {
  /**
   * Fields that say who made a report or that a newer method calls by another name, and not what it found. A trial may add
   * FX policies to the manifest, which changes its checksum and its cutoff.
   */
  private static final Set<String> NOT_COMPARED = Set.of("build_version", "residual_gbp", "input_sha256",
      "knowledge_cutoff");

  private final Database database;
  private final RunService runs;

  public MethodSwitch(Database database, RunService runs) {
    this.database = database;
    this.runs = runs;
  }

  /**
   * Runs that exist keep their method. The start can move to an earlier session and never to a later one, because
   * sessions in between may have been calculated with it.
   */
  public void use(String organisation, String name, int method, LocalDate firstSession) {
    requireNewer(method);
    database.inTransaction(c -> {
      BookKey book = RunService.registered(c, organisation, name);
      TradingCalendar calendar = ReferenceStore.latestCalendar(c, book.bookId())
          .orElseThrow(() -> new InvalidInputException("Register the calendar of this book first"));
      require(calendar.closes().containsKey(firstSession), "The first session is not in the calendar of this book");
      Optional<LocalDate> start = MethodStore.start(c, book.bookId(), method);
      require(start.isEmpty() || !firstSession.isAfter(start.get()), "This book uses method " + method
          + " from " + start.orElse(null) + " on. The start can only move to an earlier session");
      if (runs.methods().choose(method).needsFxPolicy()) {
        LocalDate opening = calendar.before(firstSession).orElseThrow(
            () -> new InvalidInputException("The calendar of this book has no session before the first one"));
        require(ReferenceStore.rules(c, book.bookId()).fxInForce(opening, Instant.now()).isPresent(),
            "Method " + method + " needs an FX policy that applied on " + opening + ", when its first session opens");
      }
      if (start.isEmpty() || firstSession.isBefore(start.get())) {
        MethodStore.insert(c, book, method, firstSession);
      }
      return null;
    });
  }

  public record Difference(String field, String before, String after) {}

  /** One current run under the other method. Refused files have problems or a reason, and no differences. */
  public record Session(LocalDate closing, UUID runId, int method, boolean refused, String reason,
      List<Problem> problems, List<Difference> differences) {
    boolean same() {
      return !refused && differences.isEmpty();
    }
  }

  /** Runs without figures are only counted: nothing can be compared with them. */
  public record Check(List<Session> sessions, int withoutFigures) {
    public boolean same() {
      return sessions.stream().allMatch(Session::same);
    }
  }

  /** Calculates every current run of an older method again with this one. Stores nothing. */
  public Check check(String organisation, String name, int method) {
    requireNewer(method);
    database.inTransaction(c -> RunService.registered(c, organisation, name));
    List<Session> sessions = new ArrayList<>();
    int withoutFigures = 0;
    for (HistoryEntry run : runs.history(organisation, name)) {
      if (run.supersededBy() != null || run.method() >= method) {
        continue;
      }
      if (run.dataState() == null || run.dataState().equals(Outcome.INVALID.status())) {
        withoutFigures++;
        continue;
      }
      BatchSession again = runs.under(method, run.runId());
      boolean refused = again.result() == null;
      sessions.add(new Session(run.closingSession(), run.runId(), run.method(), refused, again.reason(),
          refused && again.set() != null ? again.set().problems() : List.of(),
          refused ? List.of() : differences(runs.result(run.runId()).report(), again.report())));
    }
    return new Check(sessions, withoutFigures);
  }

  private void requireNewer(int method) {
    require(method > Methods.FIRST && runs.methods().numbers().contains(method),
        "This version of Atlas has no method " + method + " that a book could change to");
  }

  /** What the older report says differently. A field that only the newer one has is no contradiction. */
  private static List<Difference> differences(String stored, JsonNode again) {
    List<Difference> found = new ArrayList<>();
    try {
      compare("", new ObjectMapper().readTree(stored), again, found);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("A stored report is not JSON", e);
    }
    return found;
  }

  private static void compare(String path, JsonNode before, JsonNode after, List<Difference> found) {
    if (before.isObject() && after.isObject()) {
      for (Map.Entry<String, JsonNode> field : before.properties()) {
        if (!NOT_COMPARED.contains(field.getKey())) {
          compare(path + (path.isEmpty() ? "" : ".") + field.getKey(), field.getValue(),
              after.path(field.getKey()), found);
        }
      }
    } else if (!before.equals(after)) {
      found.add(new Difference(path, text(before), text(after)));
    }
  }

  private static String text(JsonNode node) {
    return node.isMissingNode() ? null : node.isTextual() ? node.asText() : node.toString();
  }
}
