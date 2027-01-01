package atlas.adapters.http;

import atlas.adapters.http.Views.RatesView;
import atlas.application.RateService;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The reference rates that the organisation of a book collects. */
@RestController
class RateController {
  private final RateService rates;

  RateController(RateService rates) {
    this.rates = rates;
  }

  /** Newest day first, with the days that have no rate. Without dates it is the last month. */
  @GetMapping("/v1/books/{bookId}/rates")
  RatesView rates(@AuthenticationPrincipal OidcUser user, @PathVariable UUID bookId,
      @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
    return RatesView.of(rates.rates(user.getSubject(), bookId, from, to));
  }
}
