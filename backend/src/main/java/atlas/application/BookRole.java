package atlas.application;

import java.util.Set;

/** The access matrix of the engineering contract, section 10. Reviewing and publishing come with D3. */
public enum BookRole {
  OPERATIONS(Action.READ, Action.IMPORT),
  ANALYST(Action.READ, Action.RUN),
  REVIEWER(Action.READ),
  /** Sees published reports only, and nothing can be published yet. */
  PORTFOLIO_MANAGER();

  public enum Action { READ, IMPORT, RUN }

  private final Set<Action> actions;

  BookRole(Action... actions) {
    this.actions = Set.of(actions);
  }

  public boolean allows(Action action) {
    return actions.contains(action);
  }
}
