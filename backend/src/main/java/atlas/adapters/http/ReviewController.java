package atlas.adapters.http;

import static atlas.adapters.http.ApiController.checked;
import static atlas.domain.InvalidInputException.require;

import atlas.adapters.ReviewStore.Access;
import atlas.adapters.ReviewStore.Publication;
import atlas.adapters.http.Views.NoteAddedView;
import atlas.adapters.http.Views.PageView;
import atlas.adapters.http.Views.PublicationView;
import atlas.adapters.http.Views.ReviewView;
import atlas.application.ReviewService;
import atlas.application.ReviewService.Decision;
import atlas.application.ReviewService.Download;
import atlas.report.PublishedReport;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Decisions on a run and the reports published from it. */
@RestController
@RequestMapping("/v1/books/{bookId}")
class ReviewController {
  private static final int MAX_PAGE = 100;

  private final ReviewService reviews;

  ReviewController(ReviewService reviews) {
    this.reviews = reviews;
  }

  /** Acknowledge each breach by its exception ID when approving. */
  record ReviewBody(
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"SUBMIT", "REJECT", "APPROVE"})
          String action,
      List<String> acknowledgedBreachIds, String comment) {}

  /** What each decision needs, and why it is not possible now. Send the ETag back with the decision. */
  @GetMapping("/runs/{runId}/reviews")
  ResponseEntity<ReviewView> review(
      @AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId) {
    ReviewView view = ReviewView.of(reviews.review(user.getSubject(), bookId, runId));
    return ResponseEntity.ok().eTag(view.version()).body(view);
  }

  @PostMapping(path = "/runs/{runId}/reviews", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  NoteAddedView decide(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable UUID runId,
      @RequestHeader("Idempotency-Key") String key,
      @RequestHeader(name = "If-Match", required = false) String version, @RequestBody ReviewBody body) {
    require(body.action() != null && List.of("SUBMIT", "REJECT", "APPROVE").contains(body.action()),
        "action must be SUBMIT, REJECT or APPROVE");
    List<String> acknowledged = body.acknowledgedBreachIds() == null ? List.of() : body.acknowledgedBreachIds();
    require(acknowledged.stream().allMatch(id -> id != null && id.length() <= 20), "Unknown breach ID");
    return new NoteAddedView(reviews.decide(user.getSubject(), bookId, runId, checked(key), version(version),
        new ReviewService.Request(Decision.valueOf(body.action()), acknowledged, body.comment())));
  }

  /** Publishes an approved run. A run is published once, and the report never changes afterwards. */
  @PostMapping("/runs/{runId}/publications")
  @ResponseStatus(HttpStatus.CREATED)
  PublicationView publish(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @RequestHeader("Idempotency-Key") String key,
      @RequestHeader(name = "If-Match", required = false) String version) {
    return PublicationView.of(
        reviews.publish(user.getSubject(), bookId, runId, checked(key), version(version)));
  }

  /** Newest first. Every role on the book may read these. */
  @GetMapping("/publications")
  PageView<PublicationView> publications(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestParam(required = false) Long cursor, @RequestParam(defaultValue = "50") int limit) {
    require(limit >= 1 && limit <= MAX_PAGE, "limit must be from 1 to " + MAX_PAGE);
    List<Publication> found = reviews.publications(user.getSubject(), bookId, cursor, limit + 1);
    List<Publication> page = found.subList(0, Math.min(limit, found.size()));
    return new PageView<>(page.stream().map(PublicationView::of).toList(),
        found.size() > limit ? String.valueOf(page.getLast().position()) : null);
  }

  @GetMapping("/runs/{runId}/publications/{publicationId}")
  PublicationView publication(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @PathVariable UUID publicationId) {
    return PublicationView.of(reviews.publication(user.getSubject(), bookId, runId, publicationId));
  }

  /** The published JSON, byte for byte. */
  @GetMapping(path = "/runs/{runId}/publications/{publicationId}/report.json",
      produces = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> publishedJson(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @PathVariable UUID publicationId) {
    Download d = reviews.download(user.getSubject(), bookId, runId, publicationId, Access.PUBLISHED_JSON);
    return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"atlas-"
        + d.publication().closingSession() + "-revision-" + d.publication().revision() + ".json\"").body(d.content());
  }

  /** The published page to print, byte for byte. */
  @GetMapping(path = "/runs/{runId}/publications/{publicationId}/report.html", produces = "text/html;charset=UTF-8")
  ResponseEntity<byte[]> publishedPage(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable UUID runId, @PathVariable UUID publicationId) {
    Download d = reviews.download(user.getSubject(), bookId, runId, publicationId, Access.PUBLISHED_HTML);
    return ResponseEntity.ok().header("Content-Security-Policy", PublishedReport.CONTENT_SECURITY_POLICY)
        .body(d.content());
  }

  private static String version(String ifMatch) {
    if (ifMatch == null) {
      throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED);
    }
    require(ifMatch.matches("\"[A-Za-z0-9-]{1,100}\""), "If-Match must be the ETag of this run's reviews");
    return ifMatch.substring(1, ifMatch.length() - 1);
  }
}
