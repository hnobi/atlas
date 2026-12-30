package atlas.adapters.http;

import static atlas.domain.InvalidInputException.require;

import atlas.adapters.RunStore.Cursor;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.RunFilter;
import atlas.adapters.http.Views.BookView;
import atlas.adapters.http.Views.DriversView;
import atlas.adapters.http.Views.ExceptionView;
import atlas.adapters.http.Views.HoldingView;
import atlas.adapters.http.Views.ImportView;
import atlas.adapters.http.Views.InputsView;
import atlas.adapters.http.Views.ManifestView;
import atlas.adapters.http.Views.MeView;
import atlas.adapters.http.Views.PageView;
import atlas.adapters.http.Views.PreviewView;
import atlas.adapters.http.Views.RunAcceptedView;
import atlas.adapters.http.Views.RunRow;
import atlas.adapters.http.Views.RunView;
import atlas.adapters.http.Views.WaitingView;
import atlas.application.BookService;
import atlas.application.BookService.RunDetail;
import atlas.application.BookService.RunRequest;
import atlas.domain.InvalidInputException;
import atlas.ingestion.SourceFile;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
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

@RestController
@RequestMapping("/v1")
class ApiController {
  record RunBody(
      UUID manifestId, LocalDate openingDate, LocalDate closingDate, Instant knowledgeCutoff, Long bookRevision) {}

  private static final int MAX_PAGE = 100;
  private static final Set<String> JOB = Set.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED");
  private static final Set<String> DATA = Set.of("INVALID", "BLOCKED", "READY_FOR_REVIEW");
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
    return new WaitingView(waiting.missingSessions(), waiting.imports().stream().map(ImportView::of).toList());
  }

  @PostMapping(path = "/books/{bookId}/manifests", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ManifestView importSet(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestHeader("Idempotency-Key") String key, @RequestPart MultipartFile manifest,
      @RequestPart List<MultipartFile> files) throws IOException {
    return new ManifestView(books.importSet(
        user.getSubject(), bookId, checked(key), SourceFile.of(manifest.getBytes()), named(files)));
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
      @RequestParam(required = false) String risk, @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to, @RequestParam(required = false) String submittedBy,
      @RequestParam(defaultValue = "false") boolean current, @RequestParam(defaultValue = "newest") String order,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "50") int limit) {
    require(limit >= 1 && limit <= MAX_PAGE, "limit must be from 1 to " + MAX_PAGE);
    require((job == null || JOB.contains(job)) && (data == null || DATA.contains(data))
        && (risk == null || RISK.contains(risk)), "Unknown job, data or risk state");
    require(order.equals("newest") || order.equals("attention"), "order must be newest or attention");
    boolean urgent = order.equals("attention");
    Cursor after = null;
    if (cursor != null) {
      try {
        String[] parts = cursor.split("_", 3);
        after = new Cursor(Integer.parseInt(parts[0]), LocalDate.parse(parts[1]), UUID.fromString(parts[2]));
      } catch (DateTimeParseException | IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
        throw new InvalidInputException("cursor must be a nextCursor from an earlier page");
      }
    }
    // One more than asked for shows whether another page exists.
    List<HistoryEntry> found = books.runs(
        user.getSubject(), bookId,
        new RunFilter(job, data, risk, from, to, submittedBy, current, urgent, after, limit + 1));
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
    return books.report(user.getSubject(), bookId, runId).getBytes(StandardCharsets.UTF_8);
  }

  @GetMapping("/books/{bookId}/runs/{runId}/holdings")
  PageView<HoldingView> holdings(
      @AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return all(Views.holdings(figures(user, bookId, runId)));
  }

  @GetMapping("/books/{bookId}/runs/{runId}/exceptions")
  PageView<ExceptionView> exceptions(
      @AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return all(Views.exceptions(figures(user, bookId, runId)));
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

  /** Every revision for the same two sessions, oldest first. */
  @GetMapping("/books/{bookId}/runs/{runId}/history")
  PageView<RunRow> history(
      @AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    return all(books.revisions(user.getSubject(), bookId, runId).stream().map(RunRow::of).toList());
  }

  private JsonNode figures(OidcUser user, UUID bookId, UUID runId) {
    return Views.read(books.figures(user.getSubject(), bookId, runId));
  }

  private static <T> PageView<T> all(List<T> items) {
    return new PageView<>(items, null);
  }

  private static String checked(String key) {
    require(key.matches("[\\x21-\\x7e]{1,200}"), "Idempotency-Key must be 1 to 200 visible ASCII characters");
    return key;
  }
}
