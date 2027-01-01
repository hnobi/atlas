package atlas.domain;

import atlas.domain.Security.Identifier;
import atlas.domain.Security.Name;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The confirmed instruments of an organisation at one moment. It finds and never chooses. */
public final class Securities {
  public static final Securities NONE = new Securities(List.of());

  /** The key is the one the database gave to this version. */
  public record Version(long key, int number, Security security) {
    /** What a manifest calls it. */
    public String label() {
      return security.id() + "/" + number;
    }
  }

  /** The name is the one that is registered, which may say where it trades although nobody asked. */
  public record Match(Version version, Name name) {}

  private record Entry(Version version, Identifier identifier) {}

  private final Map<String, List<Entry>> byValue = new HashMap<>();

  public Securities(List<Version> versions) {
    for (Version v : versions) {
      v.security().identifiers().forEach(
          i -> byValue.computeIfAbsent(i.name().value(), k -> new ArrayList<>()).add(new Entry(v, i)));
    }
  }

  /** Each security that had this name on any of these days, once. More than one is for a person to decide. */
  public List<Match> find(Name name, LocalDate from, LocalDate to) {
    List<Match> found = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (Entry e : byValue.getOrDefault(name.value(), List.of())) {
      if (e.identifier().name().matches(name) && e.identifier().overlaps(from, to)
          && seen.add(e.version().security().id())) {
        found.add(new Match(e.version(), e.identifier().name()));
      }
    }
    return found;
  }
}
