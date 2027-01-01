package atlas.domain;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One share or fund as an organisation knows it, whatever a source calls it. A position is held in the security, and a
 * price belongs to one of its listings. The ID is what the Atlas files call it, and says nothing by itself.
 */
public record Security(String id, String name, AssetClass assetClass, String issuer, @Nullable String country,
    List<Listing> listings, List<Identifier> identifiers) {
  public enum AssetClass { EQUITY, ETF }

  /** A source code is what one source calls it in its own exports. */
  public enum Scheme { ISIN, TICKER, FIGI, SOURCE_CODE }

  private static final int MAX_TEXT = 200;
  private static final int MAX_LISTINGS = 20;
  private static final int MAX_IDENTIFIERS = 100;

  /** Where it trades. The price unit is the currency, or GBX for prices in pence. Prices are taken from the primary one. */
  public record Listing(String venue, String currency, String priceUnit, boolean primary) {
    public Listing {
      require(venue.matches("[A-Z0-9]{4}"), "An exchange is given as its market code of four characters, such as XNAS");
      require(currency.matches("[A-Z]{3}"), "A currency is given as three capital letters");
      require(priceUnit.equals(currency) || currency.equals("GBP") && priceUnit.equals("GBX"),
          "Prices are in the currency of the listing, or in GBX for one in pounds");
    }
  }

  /** What to look for. Only a ticker always needs an exchange, and only a source code has a source. */
  public record Name(Scheme scheme, String value, @Nullable String venue, @Nullable String source) {
    public Name {
      text(value, "Identifier");
      require(scheme != Scheme.ISIN || isIsin(value), "This is not an ISIN. It has 12 characters, and the last one is a check digit");
      require(scheme != Scheme.FIGI || value.matches("[A-Z0-9]{12}"), "A FIGI has 12 capital letters and digits");
      require(scheme != Scheme.TICKER || venue != null, "A ticker needs its exchange, because others use the same letters");
      require(scheme != Scheme.ISIN || venue == null, "An ISIN identifies the security and not where it trades");
      require((scheme == Scheme.SOURCE_CODE) == (source != null), "A source code needs its source, and nothing else has one");
    }

    /** Sources are compared as everywhere else, without regard to capitals. Identifiers are compared as they are. */
    boolean matches(Name other) {
      return scheme == other.scheme && value.equals(other.value)
          && (source == null ? other.source == null : source.equalsIgnoreCase(other.source))
          && (scheme != Scheme.TICKER || Objects.equals(venue, other.venue));
    }

    public String label() {
      return scheme + " " + value + (venue == null ? "" : " at " + venue) + (source == null ? "" : " of " + source);
    }
  }

  /** Both days belong to the time in which the name is used. Without a last day it still is. */
  public record Identifier(Name name, LocalDate validFrom, @Nullable LocalDate validTo) {
    public Identifier {
      require(validTo == null || !validTo.isBefore(validFrom), "An identifier cannot end before it starts");
    }

    public boolean overlaps(LocalDate from, LocalDate to) {
      return !validFrom.isAfter(to) && (validTo == null || !validTo.isBefore(from));
    }

    boolean collides(Identifier other) {
      return name.matches(other.name) && overlaps(other.validFrom, other.validTo == null ? LocalDate.MAX : other.validTo);
    }
  }

  public Security {
    require(id.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,39}"),
        "An instrument ID has at most 40 letters, digits, points and hyphens");
    text(name, "Name");
    text(issuer, "Issuer");
    require(country == null || country.matches("[A-Z]{2}"), "A country is given as two capital letters");
    listings = List.copyOf(listings);
    identifiers = List.copyOf(identifiers);
    require(!listings.isEmpty() && listings.size() <= MAX_LISTINGS, "An instrument has from 1 to " + MAX_LISTINGS + " listings");
    require(listings.stream().filter(Listing::primary).count() == 1, "Exactly one listing has to be the primary one");
    Set<String> venues = new HashSet<>();
    listings.forEach(l -> require(venues.add(l.venue()), "An exchange is named twice"));
    require(!identifiers.isEmpty() && identifiers.size() <= MAX_IDENTIFIERS,
        "An instrument has from 1 to " + MAX_IDENTIFIERS + " identifiers");
    for (int i = 0; i < identifiers.size(); i++) {
      Identifier one = identifiers.get(i);
      require(one.name().venue() == null || venues.contains(one.name().venue()),
          "An identifier names an exchange where the instrument has no listing");
      require(identifiers.subList(0, i).stream().noneMatch(one::collides), "An identifier is there twice for the same time");
    }
    // Files from before may use the ISIN as the ID. That of another security would mislead everybody.
    String self = id;
    require(!isIsin(id) || identifiers.stream().anyMatch(
        i -> i.name().scheme() == Scheme.ISIN && i.name().value().equals(self)), "The ID is the ISIN of something else");
  }

  public Listing primary() {
    return listings.stream().filter(Listing::primary).findFirst().orElseThrow();
  }

  /** A name that both would have at the same time, or null. */
  public @Nullable Name sharedWith(Security other) {
    return identifiers.stream().filter(i -> other.identifiers.stream().anyMatch(i::collides)).map(Identifier::name)
        .findFirst().orElse(null);
  }

  /** Letters count as two digits. From the right every second digit is doubled, and the sum has to end in zero. */
  static boolean isIsin(String text) {
    if (!text.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")) {
      return false;
    }
    StringBuilder digits = new StringBuilder();
    text.chars().forEach(c -> digits.append(Character.digit(c, 36)));
    int sum = 0;
    for (int i = 0; i < digits.length(); i++) {
      int digit = digits.charAt(digits.length() - 1 - i) - '0';
      int counted = i % 2 == 0 ? digit : digit * 2;
      sum += counted / 10 + counted % 10;
    }
    return sum % 10 == 0;
  }

  private static void text(String value, String what) {
    requireText(value, what);
    require(value.length() <= MAX_TEXT, what + " may have at most " + MAX_TEXT + " characters");
  }
}
