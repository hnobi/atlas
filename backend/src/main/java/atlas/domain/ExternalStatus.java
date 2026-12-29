package atlas.domain;

/** Whether an external party's valuation agrees. UNVERIFIED means none was supplied, which is not a pass. */
public enum ExternalStatus {
  UNVERIFIED,
  VERIFIED,
  BREAK
}
