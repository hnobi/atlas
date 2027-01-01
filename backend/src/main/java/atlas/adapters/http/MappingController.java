package atlas.adapters.http;

import static atlas.adapters.http.ApiController.checked;
import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import atlas.adapters.http.Views.MappingTestView;
import atlas.adapters.http.Views.MappingVersionView;
import atlas.adapters.http.Views.MappingView;
import atlas.adapters.http.Views.MappingsView;
import atlas.application.MappingService;
import atlas.application.MappingService.Stored;
import atlas.ingestion.SourceFile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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

/**
 * How to read exports in other layouts. Mappings belong to the organisation of the book. Reading them needs the
 * Operations role on this book, and changing them the same role on every book of the organisation.
 */
@RestController
@RequestMapping("/v1/books/{bookId}/mappings")
class MappingController {
  private static final int MAX_NAME = 200;

  /** The mapping as JSON text. What was saved is what is tested and activated, to the byte. */
  record MappingBody(@Nullable String definition) {}

  private final MappingService mappings;

  MappingController(MappingService mappings) {
    this.mappings = mappings;
  }

  /** Every version, and what a mapping can say about each input. */
  @GetMapping
  MappingsView mappings(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId) {
    return MappingsView.of(mappings.listing(user.getSubject(), bookId));
  }

  @GetMapping("/{name}/{version}")
  MappingView mapping(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId, @PathVariable String name,
      @PathVariable String version) {
    Stored s = mappings.stored(user.getSubject(), bookId, name, version);
    return new MappingView(MappingVersionView.of(s.entry()), s.definition(), s.mayChange());
  }

  /** Reads an export with a mapping that may not be finished. Stores neither. */
  @PostMapping(path = "/tests", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  MappingTestView test(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestHeader("Idempotency-Key") String key, @RequestPart MultipartFile file, @RequestPart String definition)
      throws IOException {
    checked(key); // Required of every POST. This one changes nothing.
    return MappingTestView.of(
        mappings.test(user.getSubject(), bookId, text(definition), SourceFile.of(file.getBytes())));
  }

  /** Saves a draft. The same one again changes nothing, and a changed one needs the next version. */
  @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  MappingVersionView save(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestHeader("Idempotency-Key") String key, @RequestBody MappingBody body) {
    checked(key); // The name, version and content say whether it is the same request.
    require(body.definition() != null, "definition is missing");
    return MappingVersionView.of(mappings.save(user.getSubject(), bookId, text(body.definition())));
  }

  /**
   * Uses this version from now on, if it reads every row of the sample. Somebody else has to have written it. Replaces
   * is the version in use when the person looked. The sample is not stored.
   */
  @PostMapping(path = "/{name}/{version}/activations", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  MappingVersionView activate(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable String name, @PathVariable String version, @RequestHeader("Idempotency-Key") String key,
      @RequestParam(required = false) String replaces, @RequestPart MultipartFile file, @RequestPart String evidence)
      throws IOException {
    checked(key);
    String path = requireText(file.getOriginalFilename(), "File name");
    String sample = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
    require(sample.length() <= MAX_NAME, "A file name may have at most " + MAX_NAME + " characters");
    return MappingVersionView.of(mappings.activate(user.getSubject(), bookId, name, version, replaces, sample,
        SourceFile.of(file.getBytes()), evidence));
  }

  private static SourceFile text(String definition) {
    return SourceFile.of(definition.getBytes(StandardCharsets.UTF_8));
  }
}
