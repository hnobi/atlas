package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;
import static atlas.ingestion.StrictJson.array;
import static atlas.ingestion.StrictJson.requireOnly;
import static atlas.ingestion.StrictJson.text;

import atlas.domain.InvalidInputException;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * What an organisation says about one source. The name is what manifests give as producing_system. Upstreams are all
 * the sources its records rest on, also indirectly, because Atlas cannot find out about them.
 */
public record SourceDeclaration(String name, String version, String operator, String system, List<String> upstreams,
    Set<Role> roles, Basis basis, ZoneId zone, String licence) {
  public enum Basis { TRADE_DATE, SETTLED, NOT_APPLICABLE }

  private static final String WHERE = "source";
  private static final Set<String> FIELDS =
      Set.of("name", "version", "operator", "system", "upstreams", "roles", "basis", "time_zone", "licence");

  public static SourceDeclaration read(byte[] content) {
    JsonNode root = StrictJson.parse(content);
    requireOnly(root, FIELDS, WHERE);
    List<String> upstreams = texts(root, "upstreams");
    List<String> roles = texts(root, "roles");
    require(!roles.isEmpty(), "source.roles must name at least one role");
    Set<Role> known = EnumSet.noneOf(Role.class);
    roles.forEach(r -> require(known.add(value(Role.class, r, "roles")), "source.roles names a role twice"));
    return new SourceDeclaration(label(root, "name"), label(root, "version"), label(root, "operator"),
        label(root, "system"), upstreams, known, value(Basis.class, text(root, "basis", WHERE), "basis"),
        zone(text(root, "time_zone", WHERE)), label(root, "licence"));
  }

  private static List<String> texts(JsonNode root, String field) {
    List<String> values = new ArrayList<>();
    for (JsonNode v : array(root, field, WHERE)) {
      require(v.isTextual(), "source." + field + " must hold strings");
      values.add(requireText(v.textValue(), "source." + field));
    }
    return List.copyOf(values);
  }

  private static <E extends Enum<E>> E value(Class<E> type, String name, String field) {
    try {
      return Enum.valueOf(type, name);
    } catch (IllegalArgumentException e) {
      throw new InvalidInputException("source." + field + " must be one of "
          + List.of(type.getEnumConstants()));
    }
  }

  private static ZoneId zone(String name) {
    try {
      return ZoneId.of(name);
    } catch (DateTimeException e) {
      throw new InvalidInputException("source.time_zone must be a zone such as Europe/London");
    }
  }

  private static String label(JsonNode root, String field) {
    return requireText(text(root, field, WHERE), "source." + field);
  }
}
