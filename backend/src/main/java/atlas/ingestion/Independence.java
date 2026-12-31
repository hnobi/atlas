package atlas.ingestion;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * How independent the record behind each check is of what it checks, going by the registered sources. It never decides
 * a figure or a status. See docs/adr/0010.
 */
public final class Independence {
  public enum Fact {
    UNITS(Role.CONTROL_POSITIONS, Role.OPENING_POSITIONS, Role.ACTIVITY),
    CASH(Role.CONTROL_CASH, Role.OPENING_CASH, Role.ACTIVITY),
    /** Also of the prices and rates: an independent count at the same prices is no independent value. */
    EXTERNAL_VALUATION(Role.EXTERNAL_VALUATION, Role.OPENING_POSITIONS, Role.OPENING_CASH, Role.ACTIVITY, Role.PRICES,
        Role.FX);

    private final Role control;
    private final List<Role> checked;

    Fact(Role control, Role... checked) {
      this.control = control;
      this.checked = List.of(checked);
    }
  }

  /** The worst first. A declared connection counts at once, and the absence of one only when confirmed. */
  public enum Level { SAME_PARTY, SHARED_SOURCE, UNKNOWN, INDEPENDENT, MISSING }

  public record Grounds(Fact fact, Level level, String reason) {}

  /** The latest version of a source, and the last day of its confirmation if it has one. */
  public record Registered(SourceDeclaration declaration, @Nullable LocalDate confirmedUntil) {}

  private record Link(Level level, String reason) {}

  private Independence() {}

  /** Names are compared without regard to case. */
  public static String key(String name) {
    return name.toLowerCase(Locale.ROOT);
  }

  /** Pass the sources by key. */
  public static List<Grounds> of(RunManifest set, Map<String, Registered> sources, LocalDate today) {
    List<Grounds> all = new ArrayList<>();
    for (Fact fact : Fact.values()) {
      BatchManifest control = set.batches().stream().filter(b -> b.role() == fact.control).findFirst().orElse(null);
      if (control == null) {
        all.add(new Grounds(fact, Level.MISSING, "Nothing was supplied to compare with"));
        continue;
      }
      Link worst = set.batches().stream().filter(b -> fact.checked.contains(b.role()))
          .map(b -> link(control, b, sources, today)).min(Comparator.comparing(Link::level)).orElseThrow();
      all.add(new Grounds(fact, worst.level(), worst.reason()));
    }
    return all;
  }

  private static Link link(BatchManifest control, BatchManifest checked, Map<String, Registered> sources,
      LocalDate today) {
    String a = control.producingSystem();
    String b = checked.producingSystem();
    if (key(a).equals(key(b))) {
      return new Link(Level.SAME_PARTY, "Both sides come from " + a);
    }
    Registered one = sources.get(key(a));
    Registered other = sources.get(key(b));
    if (one != null && other != null) {
      if (key(one.declaration().operator()).equals(key(other.declaration().operator()))) {
        return new Link(Level.SAME_PARTY, one.declaration().operator() + " operates both " + a + " and " + b);
      }
      List<String> theirs = origins(other.declaration()).map(Independence::key).toList();
      String shared = origins(one.declaration()).filter(o -> theirs.contains(key(o))).findFirst().orElse(null);
      if (shared != null) {
        return new Link(Level.SHARED_SOURCE, a + " and " + b + " both rest on " + shared);
      }
    }
    String doubt = Stream.of(doubt(control, one, today), doubt(checked, other, today)).filter(Objects::nonNull)
        .findFirst().orElse(null);
    if (doubt != null) {
      return new Link(Level.UNKNOWN, doubt);
    }
    LocalDate until = Stream.of(one, other).map(Registered::confirmedUntil).min(Comparator.naturalOrder()).orElseThrow();
    return new Link(Level.INDEPENDENT, "Confirmed until " + until);
  }

  private static Stream<String> origins(SourceDeclaration d) {
    return Stream.concat(Stream.of(d.name(), d.system()), d.upstreams().stream());
  }

  /** Why a source cannot be relied on, or null. */
  private static @Nullable String doubt(BatchManifest batch, @Nullable Registered source, LocalDate today) {
    String name = batch.producingSystem();
    if (source == null) {
      return name + " is not registered";
    }
    if (!source.declaration().roles().contains(batch.role())) {
      return name + " is not registered for " + batch.role();
    }
    LocalDate until = source.confirmedUntil();
    if (until == null) {
      return "Nobody has confirmed the declaration of " + name;
    }
    return until.isBefore(today) ? "The confirmation of " + name + " ended on " + until : null;
  }
}
