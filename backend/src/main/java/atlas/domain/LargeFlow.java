package atlas.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * A contribution or withdrawal that is large for the book. It is shown because a cost or profit booked as a flow
 * hides in it. It is not a finding, so it changes no status.
 */
public record LargeFlow(String eventId, BigDecimal amountUsd, BigDecimal shareOfOpening) {

  /** Those above the limit, a fraction of the opening value. Both sides use the opening rate. */
  public static List<LargeFlow> above(BigDecimal limit, CloseResult result) {
    BigDecimal opening = result.figures().opening();
    BigDecimal rate = result.book().openingFx().toBase(Currency.USD);
    List<LargeFlow> large = new ArrayList<>();
    for (Event event : result.book().events()) {
      if (event instanceof Event.Flow f && f.amount().abs().multiply(rate).compareTo(limit.multiply(opening)) > 0) {
        large.add(new LargeFlow(f.id(), f.amount(), Decimals.divide(f.amount().multiply(rate), opening)));
      }
    }
    return List.copyOf(large);
  }
}
