package atlas.domain;

/**
 * The outcome of an optional check. UNVERIFIED means there was nothing to compare with, or
 * nothing independent of the figures it agrees with. Neither is a pass.
 */
public enum CheckStatus {
  UNVERIFIED,
  VERIFIED,
  BREAK
}
