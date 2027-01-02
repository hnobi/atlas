package atlas.domain;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import java.math.BigDecimal;

/** What a price counts. London quotes most shares in pence: GBX, of which each is 0.01 pounds. */
public record QuotationUnit(String code, Currency currency, BigDecimal perUnit) {
  public static final QuotationUnit GBX = new QuotationUnit("GBX", Currency.GBP, new BigDecimal("0.01"));

  public QuotationUnit {
    requireText(code, "Quotation unit");
    require(perUnit.signum() > 0, "A quotation unit must be worth more than nothing");
  }

  /** GBX or the code of a currency, as files write it. */
  public static QuotationUnit named(String code) {
    return code.equals(GBX.code()) ? GBX : of(new Currency(code));
  }

  /** Prices in the currency itself. */
  public static QuotationUnit of(Currency currency) {
    return new QuotationUnit(currency.code(), currency, BigDecimal.ONE);
  }
}
