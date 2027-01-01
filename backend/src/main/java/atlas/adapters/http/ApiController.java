package atlas.adapters.http;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.InvestigationStore.Note;
import atlas.adapters.RunStore.Cursor;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.RunFilter;
import atlas.adapters.http.Views.BookView;
import atlas.adapters.http.Views.ChangesView;
import atlas.adapters.http.Views.DriversView;
import atlas.adapters.http.Views.ExceptionView;
import atlas.adapters.http.Views.ImportView;
import atlas.adapters.http.Views.InputsView;
import atlas.adapters.http.Views.InvestigationView;
import atlas.adapters.http.Views.ManifestView;
import atlas.adapters.http.Views.MeView;
import atlas.adapters.http.Views.NoteAddedView;
import atlas.adapters.http.Views.NoteView;
import atlas.adapters.http.Views.PageView;
import atlas.adapters.http.Views.PreviewView;
import atlas.adapters.http.Views.RunAcceptedView;
import atlas.adapters.http.Views.RunRow;
import atlas.adapters.http.Views.RunView;
import atlas.adapters.http.Views.ScenarioView;
import atlas.adapters.http.Views.SourceRowView;
import atlas.adapters.http.Views.IncidentView;
import atlas.adapters.http.Views.WaitingView;
import atlas.application.BookService;
import atlas.application.BookService.RunDetail;
import atlas.application.BookService.RunRequest;
import atlas.domain.InvalidInputException;
import atlas.ingestion.SourceFile;
import atlas.report.Trace;
import atlas.report.Trace.Holding;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1")
class ApiController {
  record RunBody(
      UUID manifestId, LocalDate openingDate, LocalDate closingDate, Instant knowledgeCutoff, Long bookRevision) {}

  private static final int MAX_PAGE = 100;
  private static final Set<String> JOB = Set.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED");
  private static final Set<String> DATA = Set.of("INVALID", "BLOCKED", "READY_FOR_REVIEW");
  private static final Set<String> REVIEW = Set.of("DRAFT", "SUBMITTED", "REJECTED", "APPROVED", "PUBLISHED");
  private static final Set<String> RISK = Set.of("UNAVAILABLE", "PROVISIONAL", "CLEAR", "BREACH");

  private final BookService books;

  ApiController(BookService books) {
    this.books = books;
  }

  /** The subject is what an administrator needs in order to grant access. */
  @GetMapping("/me")
  MeView me(@AuthenticationPrincipal OidcUser user) {
    return new MeView(user.getSubject());
  }

  @GetMapping("/books")
  PageView<BookView> books(@AuthenticationPrincipal OidcUser user) {
    return all(books.books(user.getSubject()).stream().map(BookView::of).toList());
  }

  /** Checks a file set and shows its rows without storing anything. */
  @PostMapping(path = "/books/{bookId}/manifests/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  PreviewView preview(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestHeader("Idempotency-Key") String key, @RequestPart MultipartFile manifest,
      @RequestPart List<MultipartFile> files) throws IOException {
    checked(key); // Required of every POST. This one changes nothing, so there is no receipt to keep.
    return PreviewView.of(
        books.preview(user.getSubject(), bookId, SourceFile.of(manifest.getBytes()), named(files)));
  }

  @GetMapping("/books/{bookId}/manifests/{manifestId}")
  ImportView importOf(
      @AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID manifestId) {
    return ImportView.of(books.importOf(user.getSubject(), bookId, manifestId));
  }

  /** Imports nobody has calculated, and sessions with nothing imported. */
  @GetMapping("/books/{bookId}/waiting")
  WaitingView waiting(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId) {
    BookService.Waiting waiting = books.waiting(user.getSubject(), bookId);
    return new WaitingView(waiting.missingSessions(), waiting.imports().stream().map(ImportView::of).toList(),
        waiting.incidents().stream().map(IncidentView::of).toList());
  }

  @PostMapping(path = "/books/{bookId}/manifests", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ManifestView importSet(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestHeader("Idempotency-Key") String key, @RequestPart MultipartFile manifest,
      @RequestPart List<MultipartFile> files, @RequestPart(required = false) String reason) throws IOException {
    return new ManifestView(books.importSet(user.getSubject(), bookId, checked(key),
        SourceFile.of(manifest.getBytes()), named(files), reason));
  }

  private static Map<String, SourceFile> named(List<MultipartFile> files) throws IOException {
    Map<String, SourceFile> named = new HashMap<>();
    for (MultipartFile file : files) {
      String name = file.getOriginalFilename();
      require(name != null && name.matches("[A-Za-z0-9][A-Za-z0-9._-]*"), "Each file needs a plain file name");
      require(named.put(name, SourceFile.of(file.getBytes())) == null, "Two files have the same name");
    }
    return named;
  }

  /** Answers before the calculation starts. Poll the status URL. */
  @PostMapping(path = "/books/{bookId}/runs", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.ACCEPTED)
  ResponseEntity<RunAcceptedView> submit(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestHeader("Idempotency-Key") String key, @RequestBody RunBody body) {
    require(body.manifestId() != null && body.openingDate() != null && body.closingDate() != null
        && body.knowledgeCutoff() != null && body.bookRevision() != null, "Every field is required");
    UUID run = books.submit(user.getSubject(), bookId, checked(key), new RunRequest(body.manifestId(),
        body.openingDate(), body.closingDate(), body.knowledgeCutoff(), body.bookRevision()));
    String url = "/v1/books/" + bookId + "/runs/" + run;
    return ResponseEntity.accepted().location(URI.create(url)).body(new RunAcceptedView(run, url));
  }

  @GetMapping("/books/{bookId}/runs")
  PageView<RunRow> runs(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestParam(required = false) String job, @RequestParam(required = false) String data,
      @RequestParam(required = false) String risk, @RequestParam(required = false) String review,
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to, @RequestParam(required = false) String submittedBy,
      @RequestParam(defaultValue = "false") boolean current, @RequestParam(defaultValue = "newest") String order,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "50") int limit) {
    require(limit >= 1 && limit <= MAX_PAGE, "limit must be from 1 to " + MAX_PAGE);
    require((job == null || JOB.contains(job)) && (data == null || DATA.contains(data))
        && (risk == null || RISK.contains(risk)) && (review == null || REVIEW.contains(review)),
        "Unknown job, data, risk or review state");
    require(order.equals("newest") || order.equals("attention"), "order must be newest or attention");
    require(submittedBy == null || submittedBy.indexOf('\0') < 0, "submittedBy must be text");
    boolean urgent = order.equals("attention");
    Cursor after = null;
    if (cursor != null) {
      try {
        String[] parts = cursor.split("_", 3);
        after = new Cursor(Integer.parseInt(parts[0]), LocalDate.parse(parts[1]), UUID.fromString(parts[2]));
        require(parts[1].length() == 10, "cursor must be a nextCursor from an earlier page"); // No year beyond 9999.
      } catch (DateTimeParseException | IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
        throw new InvalidInputException("cursor must be a nextCursor from an earlier page");
      }
    }
    // One more than asked for shows whether another page exists.
    List<HistoryEntry> found = books.runs(
        user.getSubject(), bookId,
        new RunFilter(job, data, risk, review, from, to, submittedBy, current, urgent, after, limit + 1));
    List<HistoryEntry> page = found.subList(0, Math.min(limit, found.size()));
    HistoryEntry last = page.isEmpty() ? null : page.getLast();
    String next = found.size() > limit
        ? (urgent ? last.attention() : 0) + "_" + last.closingSession() + "_" + last.runId() : null;
    return new PageView<>(page.stream().map(RunRow::of).toList(), next);
  }

  @GetMapping("/books/{bookId}/runs/{runId}")
  RunView run(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return RunView.of(books.run(user.getSubject(), bookId, runId));
  }

  /** The stored report, byte for byte. */
  @GetMapping(path = "/books/{bookId}/runs/{runId}/report", produces = MediaType.APPLICATION_JSON_VALUE)
  byte[] report(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return books.export(user.getSubject(), bookId, runId).getBytes(StandardCharsets.UTF_8);
  }

  /** Sorted, then by instrument ID. */
  @GetMapping("/books/{bookId}/runs/{runId}/holdings")
  PageView<Holding> holdings(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @RequestParam(defaultValue = "value") String sort,
      @RequestParam(defaultValue = "true") boolean descending, @RequestParam(defaultValue = "0") String cursor,
      @RequestParam(defaultValue = "50") int limit) {
    Comparator<Holding> order = switch (sort) {
      case "value" -> Comparator.comparing(h -> new BigDecimal(h.valueUsd()));
      case "units" -> Comparator.comparing(h -> new BigDecimal(h.units()));
      case "contribution" -> Comparator.comparing(h -> new BigDecimal(h.localDriversGbp()));
      case "instrument" -> Comparator.comparing(Holding::instrumentId);
      default -> throw new InvalidInputException("sort must be value, units, contribution or instrument");
    };
    List<Holding> sorted = books.trace(user.getSubject(), bookId, runId).holdings().stream()
        .sorted((descending ? order.reversed() : order).thenComparing(Holding::instrumentId)).toList();
    return page(sorted, cursor, limit);
  }

  /** How the opening value became the closing value. */
  @GetMapping("/books/{bookId}/runs/{runId}/bridge")
  Trace.Bridge bridge(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return books.trace(user.getSubject(), bookId, runId).bridge();
  }

  /** The source rows behind one driver, or behind the net flows as FLOWS. Largest first, then by label. */
  @GetMapping("/books/{bookId}/runs/{runId}/bridge/lines")
  PageView<Trace.Line> bridgeLines(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @RequestParam String driver, @RequestParam(defaultValue = "0") String cursor,
      @RequestParam(defaultValue = "50") int limit) {
    return page(books.trace(user.getSubject(), bookId, runId).lines(driver), cursor, limit);
  }

  @GetMapping("/books/{bookId}/runs/{runId}/cash")
  Trace.Cash cash(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return books.trace(user.getSubject(), bookId, runId).cash();
  }

  /** Every entry between the opening and the expected cash, in the order applied. */
  @GetMapping("/books/{bookId}/runs/{runId}/cash/steps")
  PageView<Trace.CashStep> cashSteps(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @RequestParam(defaultValue = "0") String cursor,
      @RequestParam(defaultValue = "50") int limit) {
    return page(books.trace(user.getSubject(), bookId, runId).cashSteps(), cursor, limit);
  }

  @GetMapping("/books/{bookId}/runs/{runId}/instruments/{instrumentId}")
  Trace.InstrumentTrace instrument(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @PathVariable String instrumentId) {
    return books.trace(user.getSubject(), bookId, runId).instrumentTrace(instrumentId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
  }

  /** One row of an input file by its number, and the row of the export it was made from. */
  @GetMapping("/books/{bookId}/runs/{runId}/source-row")
  SourceRowView sourceRow(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId,
      @RequestParam String file, @RequestParam int row) {
    return SourceRowView.of(books.sourceRow(user.getSubject(), bookId, runId, file, row), row);
  }

  @GetMapping("/books/{bookId}/runs/{runId}/risk")
  Trace.Risk risk(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return books.trace(user.getSubject(), bookId, runId).risk();
  }

  /** What changed from the other run to this one. */
  @GetMapping("/books/{bookId}/runs/{runId}/changes")
  ChangesView changes(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId,
      @RequestParam UUID since) {
    return ChangesView.of(books.compare(user.getSubject(), bookId, since, runId));
  }

  /** Shocks are decimal fractions: "-0.20" means a fall of 20%. */
  record ScenarioBody(String equityShock, String usdInGbpShock) {}

  @PostMapping(path = "/books/{bookId}/runs/{runId}/scenarios", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ScenarioView createScenario(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @RequestHeader("Idempotency-Key") String key, @RequestBody ScenarioBody body) {
    UUID id = books.scenario(
        user.getSubject(), bookId, runId, checked(key), body.equityShock(), body.usdInGbpShock());
    return scenario(user, bookId, runId, id);
  }

  @GetMapping("/books/{bookId}/runs/{runId}/scenarios/{scenarioId}")
  ScenarioView scenario(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId,
      @PathVariable UUID scenarioId) {
    boolean provisional = !"READY_FOR_REVIEW".equals(books.run(user.getSubject(), bookId, runId).run().dataState());
    return ScenarioView.of(books.scenario(user.getSubject(), bookId, runId, scenarioId), provisional);
  }

  @GetMapping("/books/{bookId}/runs/{runId}/exceptions/{exceptionId}")
  ResponseEntity<InvestigationView> exception(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @PathVariable String exceptionId) {
    ExceptionView exception = found(user, bookId, runId).stream()
        .filter(e -> e.id().equals(exceptionId)).findFirst()
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    BookService.Investigation all = books.investigation(user.getSubject(), bookId, runId);
    List<Note> notes = all.notes().stream().filter(n -> n.exceptionId().equals(exceptionId)).toList();
    String assignee = notes.stream().filter(n -> n.kind().equals("ASSIGNMENT")).reduce((a, b) -> b)
        .map(Note::assignee).orElse(null);
    String version = "\"" + notes.size() + "\"";
    return ResponseEntity.ok().eTag(version).body(new InvestigationView(
        exception, assignee, notes.stream().map(NoteView::of).toList(), all.assignees(), version));
  }

  record CommentBody(String text) {}

  @PostMapping(path = "/books/{bookId}/runs/{runId}/exceptions/{exceptionId}/comments",
      consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  NoteAddedView comment(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId,
      @PathVariable String exceptionId, @RequestHeader("Idempotency-Key") String key,
      @RequestBody CommentBody body) {
    return new NoteAddedView(
        books.comment(user.getSubject(), bookId, runId, exceptionId, checked(key), body.text()));
  }

  /** Leave the assignee out to hand the exception back. */
  record AssignmentBody(String assignee) {}

  @PostMapping(path = "/books/{bookId}/runs/{runId}/exceptions/{exceptionId}/assignments",
      consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  NoteAddedView assign(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId,
      @PathVariable String exceptionId, @RequestHeader("Idempotency-Key") String key,
      @RequestHeader(name = "If-Match", required = false) String version, @RequestBody AssignmentBody body) {
    if (version == null) {
      throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED);
    }
    require(version.matches("\"[0-9]{1,9}\""), "If-Match must be the exception's ETag");
    return new NoteAddedView(books.assign(user.getSubject(), bookId, runId, exceptionId, checked(key),
        body.assignee(), Integer.parseInt(version.replace("\"", ""))));
  }

  @GetMapping("/books/{bookId}/runs/{runId}/exceptions")
  PageView<ExceptionView> exceptions(
      @AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return all(found(user, bookId, runId));
  }

  private List<ExceptionView> found(OidcUser user, UUID bookId, UUID runId) {
    figures(user, bookId, runId); // Refuses a run without figures.
    return RunView.of(books.run(user.getSubject(), bookId, runId)).exceptions();
  }

  /** What moved the value, in GBP. */
  @GetMapping("/books/{bookId}/runs/{runId}/drivers")
  DriversView drivers(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return Views.drivers(figures(user, bookId, runId));
  }

  @GetMapping("/books/{bookId}/runs/{runId}/inputs")
  InputsView inputs(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    RunDetail detail = books.run(user.getSubject(), bookId, runId);
    return new InputsView(detail.run().manifestSha256(), detail.run().buildVersion(), detail.run().previousRunId(),
        books.inputs(user.getSubject(), bookId, runId));
  }

  /** Every revision for the same closing session, oldest first. */
  @GetMapping("/books/{bookId}/runs/{runId}/history")
  PageView<RunRow> history(
      @AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return all(books.revisions(user.getSubject(), bookId, runId).stream().map(RunRow::of).toList());
  }

  private JsonNode figures(OidcUser user, UUID bookId, UUID runId) {
    return Views.read(books.figures(user.getSubject(), bookId, runId));
  }

  /** Only for figures of a finished run. They never change, so the cursor is a position. */
  private static <T> PageView<T> page(List<T> items, String cursor, int limit) {
    require(limit >= 1 && limit <= MAX_PAGE, "limit must be from 1 to " + MAX_PAGE);
    require(cursor.matches("[0-9]{1,9}"), "cursor must be a nextCursor from an earlier page");
    int from = Math.min(Integer.parseInt(cursor), items.size());
    int to = Math.min(from + limit, items.size());
    return new PageView<>(items.subList(from, to), to < items.size() ? String.valueOf(to) : null);
  }

  private static <T> PageView<T> all(List<T> items) {
    return new PageView<>(items, null);
  }

  static String checked(String key) {
    require(key.matches("[\\x21-\\x7e]{1,200}"), "Idempotency-Key must be 1 to 200 visible ASCII characters");
    return key;
  }
}
