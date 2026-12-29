package atlas.domain;

/** The outcome of an optional check. UNVERIFIED means there was nothing to compare with, which is not a pass. */
public enum CheckStatus {
  UNVERIFIED,
  VERIFIED,
  BREAK
}
