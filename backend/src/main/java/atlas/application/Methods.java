package atlas.application;

import atlas.application.RefusedException.Kind;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The methods this version of Atlas can calculate with. Which one a new run gets depends on its book and session, see
 * MethodSwitch.
 */
public record Methods(List<Method> known) {
  /** The method of a book that has not changed to a newer one, and of files outside a book. */
  public static final int FIRST = 1;
  public static final Methods RELEASED = new Methods(List.of(new MethodOne(), new MethodTwo()));
  /** With the method that is being built. Only tests use it, because runs stored under a draft would not last. */
  public static final Methods DRAFT = new Methods(List.of(new MethodOne(), new MethodTwo(), new MethodThree()));

  public Methods {
    known = List.copyOf(known);
    if (known.isEmpty() || known.stream().map(Method::number).distinct().count() != known.size()) {
      throw new IllegalArgumentException("Each method needs its own number");
    }
  }

  public Set<Integer> numbers() {
    return known.stream().map(Method::number).collect(Collectors.toUnmodifiableSet());
  }

  /** The method of a stored run. Never falls back to another, because its figures would not be those of the run. */
  Method of(int number) {
    return find(number, "This run was calculated with method " + number
        + ", which this version of Atlas does not have. Its stored report can still be read");
  }

  /** The method for files that are to be calculated now. */
  public Method choose(int number) {
    return find(number, "These files need calculation method " + number + ", which this version of Atlas does not have");
  }

  private Method find(int number, String otherwise) {
    return known.stream().filter(m -> m.number() == number).findFirst()
        .orElseThrow(() -> new RefusedException(Kind.CONFLICT, "METHOD_UNSUPPORTED", otherwise));
  }
}
