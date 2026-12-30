package atlas.application;

import java.util.Set;

/** The access matrix of the engineering contract, section 10. */
public enum BookRole {
  OPERATIONS(Action.READ, Action.READ_PUBLISHED, Action.IMPORT),
  ANALYST(Action.READ, Action.READ_PUBLISHED, Action.RUN),
  REVIEWER(Action.READ, Action.READ_PUBLISHED, Action.REVIEW),
  PORTFOLIO_MANAGER(Action.READ_PUBLISHED);

  public enum Action { READ, READ_PUBLISHED, IMPORT, RUN, REVIEW }

  private final Set<Action> actions;

  BookRole(Action... actions) {
    this.actions = Set.of(actions);
  }

  public boolean allows(Action action) {
    return actions.contains(action);
  }
}
