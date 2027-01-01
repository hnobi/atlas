package atlas.adapters.http;

import static atlas.adapters.http.ApiController.checked;
import static atlas.domain.InvalidInputException.require;

import atlas.adapters.WorkspaceStore.Declaration;
import atlas.adapters.http.Views.FileAddedView;
import atlas.adapters.http.Views.ManifestView;
import atlas.adapters.http.Views.ReadingView;
import atlas.adapters.http.Views.SessionCheckView;
import atlas.adapters.http.Views.SessionFilesView;
import atlas.adapters.http.Views.SessionsView;
import atlas.application.WorkspaceService;
import atlas.application.WorkspaceService.Detail;
import atlas.application.WorkspaceService.Upload;
import atlas.ingestion.Formats;
import atlas.ingestion.Role;
import atlas.ingestion.Slot;
import atlas.ingestion.SourceFile;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Collects the files of a session one by one. Needs the Operations role. */
@RestController
@RequestMapping("/v1/books/{bookId}/workspaces")
class WorkspaceController {
  /**
   * What the source states about a file. Leave out what it does not state. If it does not say that the file is complete,
   * the person may confirm it instead, and is named for that.
   */
  record DeclarationBody(@Nullable String producingSystem, @Nullable String exportId, @Nullable String exportedAt,
      @Nullable Integer rowCount, @Nullable Boolean complete, @Nullable Boolean confirmComplete) {}

  record ConfirmBody(@Nullable String reason) {}

  private final WorkspaceService workspaces;

  WorkspaceController(WorkspaceService workspaces) {
    this.workspaces = workspaces;
  }

  @GetMapping
  SessionsView sessions(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId) {
    return SessionsView.of(workspaces.overview(user.getSubject(), bookId));
  }

  /** The files a session needs and those it has. Send the ETag back with each change. */
  @GetMapping("/{session}")
  ResponseEntity<SessionFilesView> files(
      @AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable LocalDate session) {
    return answer(workspaces.detail(user.getSubject(), bookId, session));
  }

  /**
   * Name the role and its session only if the file does not tell, and the mapping only if several fit. Name the file it
   * replaces if there is one. A file with rows that its mapping cannot read is taken, and the session waits.
   */
  @PostMapping(path = "/{session}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  FileAddedView upload(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable LocalDate session, @RequestHeader("Idempotency-Key") String key, @RequestPart MultipartFile file,
      @RequestParam(required = false) Role role, @RequestParam(required = false) LocalDate roleSession,
      @RequestParam(required = false) UUID replaces, @RequestPart(required = false) String producingSystem,
      @RequestPart(required = false) String exportedAt, @RequestPart(required = false) String mapping) throws IOException {
    require((role == null) == (roleSession == null), "role and roleSession belong together");
    String name = file.getOriginalFilename();
    require(name != null, "The file needs a name");
    return new FileAddedView(workspaces.upload(user.getSubject(), bookId, session, checked(key),
        new Upload(name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1),
            SourceFile.of(file.getBytes()), role == null ? null : new Slot(role, roleSession), replaces,
            producingSystem, time(exportedAt), mapping)));
  }

  /** How Atlas reads a file in another layout: its rows as they are, and what was made of them. */
  @GetMapping("/{session}/files/{fileId}/reading")
  ReadingView reading(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable LocalDate session, @PathVariable UUID fileId) {
    return ReadingView.of(workspaces.reading(user.getSubject(), bookId, session, fileId));
  }

  /** Reads the stored file once more, after its mapping or an instrument has changed. */
  @PostMapping("/{session}/files/{fileId}/reading")
  ResponseEntity<SessionFilesView> readAgain(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable LocalDate session, @PathVariable UUID fileId, @RequestHeader("Idempotency-Key") String key,
      @RequestHeader(name = "If-Match", required = false) String version) {
    checked(key); // Required of every POST. Sent twice, the second is refused, because the first changed the version.
    return answer(workspaces.readAgain(user.getSubject(), bookId, session, fileId, version(version)));
  }

  @PutMapping(path = "/{session}/files/{fileId}", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<SessionFilesView> declare(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable LocalDate session, @PathVariable UUID fileId,
      @RequestHeader(name = "If-Match", required = false) String version, @RequestBody DeclarationBody body) {
    return answer(workspaces.declare(user.getSubject(), bookId, session, fileId, version(version),
        new Declaration(body.producingSystem(), body.exportId(), time(body.exportedAt()), body.rowCount(),
            Boolean.TRUE.equals(body.complete()), null), Boolean.TRUE.equals(body.confirmComplete())));
  }

  /** Takes the file out of the session. What arrived stays stored. */
  @DeleteMapping("/{session}/files/{fileId}")
  ResponseEntity<SessionFilesView> remove(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable LocalDate session, @PathVariable UUID fileId,
      @RequestHeader(name = "If-Match", required = false) String version) {
    return answer(workspaces.remove(user.getSubject(), bookId, session, fileId, version(version)));
  }

  /** Judges the files as an import would. The moment of the check becomes the knowledge cutoff. */
  @PostMapping("/{session}/checks")
  ResponseEntity<SessionCheckView> check(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable LocalDate session, @RequestHeader("Idempotency-Key") String key,
      @RequestHeader(name = "If-Match", required = false) String version) {
    checked(key); // Required of every POST. Sent twice, the second is refused, because the first changed the version.
    SessionCheckView view = SessionCheckView.of(
        workspaces.check(user.getSubject(), bookId, session, version(version)));
    return ResponseEntity.ok().eTag(view.version()).body(view);
  }

  /** Imports exactly what was checked. */
  @PostMapping(path = "/{session}/confirmations", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ManifestView confirm(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable LocalDate session, @RequestHeader("Idempotency-Key") String key,
      @RequestHeader(name = "If-Match", required = false) String version, @RequestBody ConfirmBody body) {
    return new ManifestView(workspaces.confirm(
        user.getSubject(), bookId, session, checked(key), version(version), body.reason()));
  }

  private static ResponseEntity<SessionFilesView> answer(Detail detail) {
    SessionFilesView view = SessionFilesView.of(detail);
    return ResponseEntity.ok().eTag(view.version()).body(view);
  }

  private static @Nullable Instant time(@Nullable String text) {
    return text == null ? null : Formats.instant(text, "exportedAt");
  }

  private static String version(@Nullable String ifMatch) {
    if (ifMatch == null) {
      throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED);
    }
    require(ifMatch.matches("\"[A-Za-z0-9-]{1,200}\""), "If-Match must be the ETag of this session");
    return ifMatch.substring(1, ifMatch.length() - 1);
  }
}
