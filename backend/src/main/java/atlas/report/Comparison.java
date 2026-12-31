package atlas.report;

import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchResult;
import atlas.ingestion.BatchRow;
import atlas.ingestion.Role;
import atlas.ingestion.ValidationResult;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** What differs between two runs: source cells, the policy and the reported figures. */
public final class Comparison {
  /** One changed cell. A row that only one side has shows each of its values against nothing. */
  public record Cell(String role, String session, String key, String column, @Nullable String before,
      @Nullable String after, Trace.@Nullable Source beforeSource, Trace.@Nullable Source afterSource) {}

  /** The difference is that of the reported figures, and is left out if either run has none. */
  public record Figure(String name, @Nullable String before, @Nullable String after, @Nullable String difference) {}

  private static final List<String> TEXT = List.of("status", "risk_status", "external_valuation", "build_version");
  private static final List<String> AMOUNTS = List.of("opening_gbp", "flow_gbp", "pnl_gbp", "closing_gbp",
      "stressed_gbp", "scenario_change_gbp");
  private static final Map<Role, List<String>> KEYS = Map.of(
      Role.INSTRUMENTS, List.of("instrument_id", "valid_from"),
      Role.OPENING_POSITIONS, List.of("instrument_id"),
      Role.CONTROL_POSITIONS, List.of("instrument_id"),
      Role.OPENING_CASH, List.of("currency"),
      Role.CONTROL_CASH, List.of("currency"),
      Role.ACTIVITY, List.of("event_id"),
      Role.PRICES, List.of("instrument_id"),
      Role.FX, List.of("quote_ccy"),
      Role.EXTERNAL_VALUATION, List.of("session_date"),
      Role.ACTIONS, List.of("instrument_id", "action_type"));

  private record Place(Role role, String session) {}

  private Comparison() {}

  public static List<Cell> inputs(ValidationResult before, ValidationResult after) {
    Map<Place, BatchResult> old = byPlace(before);
    Map<Place, BatchResult> now = byPlace(after);
    Set<Place> places = new LinkedHashSet<>(old.keySet());
    places.addAll(now.keySet());
    List<Cell> cells = new ArrayList<>();
    for (Place place : places) {
      Map<String, BatchRow> oldRows = byKey(place.role(), old.get(place));
      Map<String, BatchRow> newRows = byKey(place.role(), now.get(place));
      Set<String> keys = new LinkedHashSet<>(oldRows.keySet());
      keys.addAll(newRows.keySet());
      for (String key : keys) {
        compare(place, key, old.get(place), oldRows.get(key), now.get(place), newRows.get(key), cells);
      }
    }
    return cells;
  }

  private static void compare(Place place, String key, BatchResult oldBatch, BatchRow old, BatchResult newBatch,
      BatchRow now, List<Cell> cells) {
    for (String column : (old == null ? now : old).values().keySet()) {
      String before = old == null ? null : old.values().get(column);
      String after = now == null ? null : now.values().get(column);
      if (before == null || !before.equals(after)) {
        cells.add(new Cell(place.role().name(), place.session(), key, column, before, after,
            source(oldBatch, old), source(newBatch, now)));
      }
    }
  }

  private static Trace.@Nullable Source source(BatchResult batch, BatchRow row) {
    return row == null ? null : new Trace.Source(batch.manifest().file(), row.number(), row.line());
  }

  private static Map<Place, BatchResult> byPlace(ValidationResult set) {
    Map<Place, BatchResult> batches = new LinkedHashMap<>();
    for (BatchResult batch : set.batches()) {
      BatchManifest m = batch.manifest();
      batches.put(new Place(m.role(), m.session().toString()), batch);
    }
    return batches;
  }

  private static Map<String, BatchRow> byKey(Role role, BatchResult batch) {
    Map<String, BatchRow> rows = new LinkedHashMap<>();
    if (batch == null) {
      return rows;
    }
    for (BatchRow row : batch.rows()) {
      String key = String.join(" ", KEYS.get(role).stream().map(row.values()::get).toList());
      String unique = key;
      for (int n = 2; rows.containsKey(unique); n++) {
        unique = key + " #" + n;
      }
      rows.put(unique, row);
    }
    return rows;
  }

  public static List<Figure> policy(ValidationResult before, ValidationResult after) {
    List<Figure> figures = new ArrayList<>();
    add(figures, "version", before.mandate().version(), after.mandate().version());
    add(figures, "profile", before.mandate().profile().name(), after.mandate().profile().name());
    add(figures, "max_weight", before.mandate().policy().maxWeight(), after.mandate().policy().maxWeight());
    add(figures, "equity_shock", before.mandate().policy().shocks().equity(),
        after.mandate().policy().shocks().equity());
    add(figures, "usd_shock", before.mandate().policy().shocks().usdInGbp(),
        after.mandate().policy().shocks().usdInGbp());
    add(figures, "large_flow", before.mandate().largeFlow(), after.mandate().largeFlow());
    add(figures, "calendar", before.calendar().version(), after.calendar().version());
    return figures.stream().filter(f -> !Objects.equals(f.before(), f.after())).toList();
  }

  private static void add(List<Figure> figures, String name, @Nullable Object before, @Nullable Object after) {
    figures.add(new Figure(name, text(before), text(after), null));
  }

  private static @Nullable String text(@Nullable Object value) {
    return value == null ? null : value instanceof BigDecimal d ? d.toPlainString() : value.toString();
  }

  /** Every reported figure, changed or not, so that nothing has to be inferred from silence. */
  public static List<Figure> outputs(JsonNode before, JsonNode after) {
    List<Figure> figures = new ArrayList<>();
    for (String name : TEXT) {
      figures.add(new Figure(name, before.path(name).asText(null), after.path(name).asText(null), null));
    }
    for (String name : AMOUNTS) {
      figures.add(amount(name, before.path(name), after.path(name)));
    }
    Set<String> ids = new LinkedHashSet<>();
    before.path("holdings").fieldNames().forEachRemaining(ids::add);
    after.path("holdings").fieldNames().forEachRemaining(ids::add);
    for (String id : ids) {
      for (String column : List.of("units", "weight_pct")) {
        Figure f = amount(id + " " + column, before.path("holdings").path(id).path(column),
            after.path("holdings").path(id).path(column));
        if (f.difference() == null || new BigDecimal(f.difference()).signum() != 0) {
          figures.add(f);
        }
      }
    }
    return figures;
  }

  private static Figure amount(String name, JsonNode before, JsonNode after) {
    String old = before.asText(null);
    String now = after.asText(null);
    return new Figure(name, old, now,
        old == null || now == null ? null : new BigDecimal(now).subtract(new BigDecimal(old)).toPlainString());
  }
}
