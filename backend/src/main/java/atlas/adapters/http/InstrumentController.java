package atlas.adapters.http;

import static atlas.adapters.http.ApiController.checked;
import static atlas.domain.InvalidInputException.require;

import atlas.adapters.http.Views.InstrumentVersionView;
import atlas.adapters.http.Views.InstrumentView;
import atlas.adapters.http.Views.InstrumentsView;
import atlas.application.InstrumentService;
import atlas.domain.InvalidInputException;
import atlas.domain.Security;
import atlas.domain.Security.AssetClass;
import atlas.domain.Security.Identifier;
import atlas.domain.Security.Listing;
import atlas.domain.Security.Name;
import atlas.domain.Security.Scheme;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which names mean the same share. Instruments belong to the organisation of the book. Reading them needs the
 * Operations role on this book, and changing them the same role on every book of the organisation.
 */
@RestController
@RequestMapping("/v1/books/{bookId}/instruments")
class InstrumentController {
  record ListingBody(@Nullable String venue, @Nullable String currency, @Nullable String priceUnit,
      @Nullable Boolean primary) {}

  record IdentifierBody(@Nullable String scheme, @Nullable String value, @Nullable String venue,
      @Nullable String source, @Nullable String validFrom, @Nullable String validTo) {}

  /** Replaces is the latest version that the person saw, and left out for a new instrument. */
  record InstrumentBody(@Nullable String instrumentId, @Nullable String name, @Nullable String assetClass,
      @Nullable String issuer, @Nullable String country, @Nullable List<ListingBody> listings,
      @Nullable List<IdentifierBody> identifiers, @Nullable Integer replaces) {}

  record EvidenceBody(@Nullable String evidence) {}

  private final InstrumentService instruments;

  InstrumentController(InstrumentService instruments) {
    this.instruments = instruments;
  }

  /** Every instrument, and the names in files of this book that lead to none. */
  @GetMapping
  InstrumentsView instruments(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId) {
    return InstrumentsView.of(instruments.overview(user.getSubject(), bookId));
  }

  @GetMapping("/{instrumentId}")
  InstrumentView instrument(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable String instrumentId) {
    return InstrumentView.of(instruments.history(user.getSubject(), bookId, instrumentId));
  }

  /** Proposes an instrument or its next version. Nobody uses it before another person confirms it. */
  @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  InstrumentVersionView propose(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestHeader("Idempotency-Key") String key, @RequestBody InstrumentBody body) {
    checked(key); // The ID, version and content say whether it is the same request.
    return InstrumentVersionView.of(instruments.propose(user.getSubject(), bookId, security(body),
        body.replaces() == null ? 0 : body.replaces()));
  }

  /** Uses this version from now on. Somebody else has to have proposed it. */
  @PostMapping(path = "/{instrumentId}/{version}/confirmations", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  InstrumentVersionView confirm(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @PathVariable String instrumentId, @PathVariable int version, @RequestHeader("Idempotency-Key") String key,
      @RequestBody EvidenceBody body) {
    checked(key);
    return InstrumentVersionView.of(instruments.confirm(user.getSubject(), bookId, instrumentId, version, body.evidence()));
  }

  private static Security security(InstrumentBody b) {
    require(b.listings() != null && b.identifiers() != null, "listings and identifiers are needed");
    return new Security(given(b.instrumentId(), "instrumentId"), given(b.name(), "name"),
        one(AssetClass.class, b.assetClass(), "assetClass"), given(b.issuer(), "issuer"), b.country(),
        b.listings().stream().map(l -> new Listing(given(l.venue(), "venue"), given(l.currency(), "currency"),
            given(l.priceUnit(), "priceUnit"), Boolean.TRUE.equals(l.primary()))).toList(),
        b.identifiers().stream().map(i -> new Identifier(new Name(one(Scheme.class, i.scheme(), "scheme"),
            given(i.value(), "value"), i.venue(), i.source()), date(given(i.validFrom(), "validFrom")),
            i.validTo() == null ? null : date(i.validTo()))).toList());
  }

  private static String given(@Nullable String value, String field) {
    return InvalidInputException.requireText(value, field);
  }

  private static LocalDate date(String text) {
    try {
      return LocalDate.parse(text);
    } catch (DateTimeException e) {
      throw new InvalidInputException("A date is written as 2025-01-31");
    }
  }

  private static <E extends Enum<E>> E one(Class<E> type, @Nullable String name, String field) {
    for (E value : type.getEnumConstants()) {
      if (value.name().equals(name)) {
        return value;
      }
    }
    throw new InvalidInputException(field + " must be one of " + List.of(type.getEnumConstants()));
  }
}
