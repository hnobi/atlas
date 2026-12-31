package atlas.application;

import atlas.adapters.BookStore;
import atlas.adapters.BookStore.GrantedBook;
import atlas.adapters.BookStore.RequestKey;
import atlas.adapters.Database;
import atlas.adapters.ReferenceStore;
import atlas.adapters.ReviewStore;
import atlas.adapters.ReviewStore.Access;
import atlas.adapters.ReviewStore.EarlierRejection;
import atlas.adapters.ReviewStore.Publication;
import atlas.adapters.ReviewStore.ReviewEvent;
import atlas.adapters.RunStore;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.SourceStore;
import atlas.adapters.SourceStore.Strength;
import atlas.application.BookRole.Action;
import atlas.application.RefusedException.Kind;
import atlas.ingestion.SourceFile;
import atlas.report.PublishedReport;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/** Submitting, deciding and publishing. What the page says is allowed and what is accepted come from one place. */
public final class ReviewService {
  public enum Decision {
    SUBMIT(Action.RUN), REJECT(Action.REVIEW), APPROVE(Action.REVIEW), PUBLISH(Action.REVIEW);

    private final Action action;

    Decision(Action action) {
      this.action = action;
    }
  }

  /** Why a decision is not possible now. */
  public record Reason(Kind kind, String code, String message) {}

  public record Option(Decision decision, List<Reason> reasons) {}

  /** Everything the decision page shows. The version changes whenever a decision could turn out differently. */
  public record Review(HistoryEntry run, String version, List<Option> options, List<ReviewEvent> events,
      Publication publication, String laterPolicy, EarlierRejection earlierRejection) {}

  public record Request(Decision decision, List<String> acknowledged, String comment) {}

  public record Download(byte[] content, Publication publication) {}

  private record Case(GrantedBook book, HistoryEntry run, long bookRevision, boolean correctionWaiting,
      List<ReviewEvent> events, Publication publication, String laterPolicy,
      EarlierRejection earlierRejection, List<Strength> strengths) {
    String version() {
      return bookRevision + "-" + run.revision() + "-" + events.size() + "-" + run.reviewState()
          + (run.supersededBy() == null ? "" : "-superseded") + (run.openingSuperseded() ? "-reopened" : "")
          + (run.openingRejected() ? "-doubted" : "")
          + (run.rulesReplaced() ? "-replaced" : "") + (run.sessionRemoved() ? "-removed" : "")
          + (laterPolicy == null ? "" : "-later" + Integer.toHexString(laterPolicy.hashCode()))
          + (earlierRejection == null ? "" : "-refused" + earlierRejection.id().toString().substring(0, 8))
          + (correctionWaiting ? "-waiting" : "")
          + strengths.stream().map(Strength::now).filter(Objects::nonNull)
              .map(g -> "-" + g.fact().ordinal() + g.level().ordinal()).collect(Collectors.joining());
    }

    ReviewEvent last(String action) {
      return events.stream().filter(e -> e.action().equals(action)).reduce((a, b) -> b).orElse(null);
    }
  }

  private final Database database;
  private final BookService books;
  private final RunService calculations;

  public ReviewService(Database database) {
    this.database = database;
    this.books = new BookService(database);
    this.calculations = new RunService(database);
  }

  public Review review(String actor, UUID bookId, UUID runId) {
    return database.inTransaction(c -> {
      Case now = read(c, actor, bookId, runId);
      List<Option> options = new ArrayList<>();
      for (Decision d : Decision.values()) {
        options.add(new Option(d, reasons(d, now, actor)));
      }
      return new Review(now.run(), now.version(), options, now.events(), now.publication(), now.laterPolicy(),
          now.earlierRejection());
    });
  }

  public UUID decide(String actor, UUID bookId, UUID runId, String key, String version, Request wanted) {
    Decision decision = wanted.decision();
    String payload = BookService.digest(String.join("\n", runId.toString(), version, wanted.toString()));
    return books.once(new RequestKey(bookId, actor, "REVIEW", key), payload, decision.action,
        (c, book, revision) -> {
          Case now = check(c, actor, bookId, runId, version, decision);
          requireComplete(wanted, now, breaches(c, runId));
          return ReviewStore.insertEvent(c, book.organisationId(), runId, decision.name(), actor, version,
              wanted.comment(), wanted.acknowledged());
        });
  }

  /** Publishes the approved run once. The report is written before the book is locked, then checked again. */
  public Publication publish(String actor, UUID bookId, UUID runId, String key, String version) {
    RequestKey request = new RequestKey(bookId, actor, "PUBLISH", key);
    String payload = BookService.digest(runId + "\n" + version);
    record Start(UUID earlier, Case now, String report) {}
    Start start = database.inTransaction(c -> {
      BookService.authorise(c, actor, bookId, Action.REVIEW);
      UUID earlier = BookService.earlier(c, request, payload).orElse(null);
      return earlier != null ? new Start(earlier, null, null)
          : new Start(null, check(c, actor, bookId, runId, version, Decision.PUBLISH),
              RunStore.result(c, runId).orElseThrow().report());
    });
    UUID id = start.earlier() != null ? start.earlier() : publish(request, payload, start.now(), start.report(), version);
    return database.inTransaction(c -> ReviewStore.publication(c, bookId, runId, id)).orElseThrow();
  }

  private UUID publish(RequestKey request, String payload, Case approved, String report, String version) {
    HistoryEntry run = approved.run();
    Evidence evidence = calculations.evidence(run.runId());
    PublishedReport written =
        PublishedReport.write(evidence.set(), evidence.result(), run, approved.events(), report,
            approved.strengths());
    return books.once(request, payload, Action.REVIEW, (c, book, revision) -> {
      Case now = check(c, request.actor(), request.bookId(), run.runId(), version, Decision.PUBLISH);
      return ReviewStore.publish(c, book.organisationId(), run.runId(), now.last("APPROVE").id(), run.revision(),
          written.json(), written.html(), request.actor());
    });
  }

  public List<Publication> publications(String actor, UUID bookId, Long before, int limit) {
    return database.inTransaction(c -> {
      BookService.authorise(c, actor, bookId, Action.READ_PUBLISHED);
      return ReviewStore.publications(c, bookId, before, limit);
    });
  }

  public Publication publication(String actor, UUID bookId, UUID runId, UUID id) {
    return database.inTransaction(c -> published(c, actor, bookId, runId, id));
  }

  /** The published bytes. Every download is recorded. */
  public Download download(String actor, UUID bookId, UUID runId, UUID id, Access kind) {
    return database.inTransaction(c -> {
      Publication p = published(c, actor, bookId, runId, id);
      String sha256 = kind == Access.PUBLISHED_JSON ? p.jsonSha256() : p.htmlSha256();
      byte[] content = ReviewStore.artifact(c, p.organisationId(), sha256);
      if (!SourceFile.of(content).sha256().equals(sha256)) {
        throw new IllegalStateException("A published report is damaged");
      }
      ReviewStore.recordAccess(c, p.organisationId(), runId, actor, kind);
      return new Download(content, p);
    });
  }

  private static Publication published(Connection c, String actor, UUID bookId, UUID runId, UUID id)
      throws SQLException {
    BookService.authorise(c, actor, bookId, Action.READ_PUBLISHED);
    return ReviewStore.publication(c, bookId, runId, id).orElseThrow(BookService::notFound);
  }

  private static Case read(Connection c, String actor, UUID bookId, UUID runId) throws SQLException {
    HistoryEntry run = BookService.readable(c, actor, bookId, runId);
    GrantedBook book = BookService.find(c, actor, bookId);
    boolean waiting = BookStore.correctionWaiting(c, bookId, run.closingSession());
    return new Case(book, run, book.revision(), waiting, ReviewStore.events(c, runId),
        ReviewStore.publicationOf(c, bookId, runId).orElse(null), ReferenceStore.laterPolicy(c, bookId, runId)
            .map(m -> m.id() + " version " + m.version() + ", recorded " + m.recordedAt()).orElse(null),
        ReviewStore.earlierRejection(c, bookId, run.closingSession(), run.revision()).orElse(null),
        SourceStore.strengths(c, runId));
  }

  private static Case check(Connection c, String actor, UUID bookId, UUID runId, String version, Decision decision)
      throws SQLException {
    Case now = read(c, actor, bookId, runId);
    if (!now.version().equals(version)) {
      throw new RefusedException(Kind.STALE, "REVIEW_CHANGED", "This run or its book has changed since you looked");
    }
    List<Reason> reasons = reasons(decision, now, actor);
    if (!reasons.isEmpty()) {
      Reason first = reasons.getFirst();
      throw new RefusedException(first.kind(), first.code(), first.message());
    }
    return now;
  }

  private static List<Reason> reasons(Decision decision, Case now, String actor) {
    List<Reason> reasons = new ArrayList<>();
    HistoryEntry run = now.run();
    if (!BookService.allows(now.book(), decision.action)) {
      reasons.add(new Reason(Kind.FORBIDDEN, "ROLE_REQUIRED",
          decision == Decision.SUBMIT ? "This needs the Analyst role" : "This needs the Reviewer role"));
    }
    boolean fits = switch (decision) {
      case SUBMIT -> List.of("DRAFT", "REJECTED").contains(run.reviewState());
      case REJECT, APPROVE -> run.reviewState().equals("SUBMITTED");
      case PUBLISH -> run.reviewState().equals("APPROVED");
    };
    if (!fits) {
      reasons.add(new Reason(Kind.CONFLICT, "INVALID_TRANSITION", switch (run.reviewState()) {
        case "DRAFT" -> "Nobody has submitted this run for review";
        case "SUBMITTED" -> decision == Decision.PUBLISH ? "It has not been approved" : "It is already under review";
        case "REJECTED" -> "It was rejected and has not been submitted again";
        case "APPROVED" -> "It is already approved";
        default -> "It is already published";
      }));
    }
    if (decision == Decision.REJECT) {
      return reasons; // Turning something down is always safe.
    }
    if (!"READY_FOR_REVIEW".equals(run.dataState())) {
      reasons.add(new Reason(Kind.CONFLICT, "NOT_READY",
          "BLOCKED".equals(run.dataState()) ? "A discrepancy is unresolved" : "The run has no figures"));
    }
    if (run.supersededBy() != null) {
      reasons.add(new Reason(Kind.CONFLICT, "RUN_SUPERSEDED", "A later revision has replaced this run"));
    }
    if (run.sessionRemoved()) {
      reasons.add(new Reason(Kind.CONFLICT, "SESSION_REMOVED",
          "The registered calendar no longer has a session on the closing date"));
    }
    if (run.rulesReplaced()) {
      reasons.add(new Reason(Kind.CONFLICT, "RULES_REPLACED",
          "Its policy or calendar is not the registered one that applies. Import its files again with the right one"));
    }
    if (run.openingSuperseded()) {
      reasons.add(new Reason(Kind.CONFLICT, "OPENING_SUPERSEDED",
          "An earlier session was corrected, needs importing again or is missing, so this one must be calculated again after it"));
    }
    if (run.openingRejected()) {
      reasons.add(new Reason(Kind.CONFLICT, "OPENING_REJECTED",
          "An earlier session was rejected. It, or a correction of it, has to be approved first"));
    }
    if (now.correctionWaiting()) {
      reasons.add(new Reason(Kind.CONFLICT, "CORRECTION_WAITING",
          "Newer files for this session or an earlier one have been imported and not calculated"));
    }
    boolean submitted = now.events().stream().anyMatch(e -> e.action().equals("SUBMIT") && e.actor().equals(actor));
    if (decision == Decision.APPROVE && (submitted || actor.equals(run.submittedBy()))) {
      reasons.add(new Reason(Kind.FORBIDDEN, "SECOND_PERSON_REQUIRED",
          "You calculated or submitted this run, so someone else must approve it"));
    }
    return reasons;
  }

  private static void requireComplete(Request wanted, Case now, List<String> breaches) {
    boolean needed = wanted.decision() != Decision.SUBMIT || now.run().reviewState().equals("REJECTED");
    if (wanted.comment() != null) {
      BookService.requireProse(wanted.comment());
    } else if (needed) {
      throw BookService.rejected("COMMENT_REQUIRED", "Say why");
    }
    List<String> expected = wanted.decision() == Decision.APPROVE ? breaches : List.of();
    if (!new TreeSet<>(expected).equals(new TreeSet<>(wanted.acknowledged()))
        || wanted.acknowledged().size() != expected.size()) {
      throw BookService.rejected("BREACHES_NOT_ACKNOWLEDGED",
          "An approval must acknowledge each limit breach of this run, and nothing else");
    }
  }

  /** The exception IDs of the limit breaches in the stored report. */
  private static List<String> breaches(Connection c, UUID runId) throws SQLException {
    try {
      JsonNode exceptions = new ObjectMapper()
          .readTree(RunStore.result(c, runId).orElseThrow(BookService::notFound).report()).path("exceptions");
      List<String> ids = new ArrayList<>();
      for (int i = 0; i < exceptions.size(); i++) {
        if (exceptions.get(i).path("kind").asText().equals("WEIGHT")) {
          ids.add("x" + (i + 1));
        }
      }
      return ids;
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("A stored report is not JSON", e);
    }
  }
}
