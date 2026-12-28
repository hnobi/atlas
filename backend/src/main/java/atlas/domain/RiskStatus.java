package atlas.domain;

/** Whether the exposure is acceptable. PROVISIONAL means the data underneath is still disputed. */
public enum RiskStatus {
  PROVISIONAL,
  CLEAR,
  BREACH
}
