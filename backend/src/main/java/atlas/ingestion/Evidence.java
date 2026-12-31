package atlas.ingestion;

/**
 * How far the record behind a check is known to be independent. Nothing here says INDEPENDENT, because Atlas has only
 * the names that the sender typed.
 */
public enum Evidence {
  /** There was nothing to compare with. */
  MISSING,
  /** It comes from the system that supplies the prices or rates, so agreeing with it proves little. */
  SHARED_SOURCE,
  /** The sender names another system. Nobody has confirmed it. */
  DECLARED;

  /** Units and cash need no such method: a control under the name of the ledger is refused. */
  public static Evidence ofValuation(RunManifest manifest) {
    return manifest.batches().stream().filter(b -> b.role() == Role.EXTERNAL_VALUATION).findFirst()
        .map(valuation -> manifest.batches().stream().anyMatch(b -> b.role().isMarket()
            && b.producingSystem().equalsIgnoreCase(valuation.producingSystem())) ? SHARED_SOURCE : DECLARED)
        .orElse(MISSING);
  }
}
