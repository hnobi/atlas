package atlas.report;

import atlas.adapters.RunStore.HistoryEntry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Knowledge time beside ingestion time. The cutoff is what the source declares. The other two were recorded by
 * Atlas, and are null if it has no record. The delay informs and decides nothing: loading history late is normal,
 * and a short delay does not prove what was known at the cutoff. See docs/adr/0014.
 */
public record Timing(Instant declaredCutoff, @Nullable Instant ingestedAt, @Nullable Instant calculatedAt) {
  public static Timing of(HistoryEntry run) {
    return new Timing(run.knowledgeCutoff().toInstant(),
        run.ingestedAt() == null ? null : run.ingestedAt().toInstant(),
        run.calculatedAt() == null ? null : run.calculatedAt().toInstant());
  }

  /** From the cutoff to the arrival of the files. Negative if they came first. */
  public @Nullable Duration delay() {
    return ingestedAt == null ? null : Duration.between(declaredCutoff, ingestedAt);
  }

  public @Nullable String delayText() {
    Duration delay = delay();
    return delay == null ? null : words(delay, "the cutoff");
  }

  /** The two largest units, cut off and not rounded. Positive is after the event. The exact value is the duration. */
  public static String words(Duration since, String event) {
    if (since.isZero()) {
      return "At " + event;
    }
    Duration d = since.abs();
    List<String> units = Stream.of(unit(d.toDaysPart(), "day"), unit(d.toHoursPart(), "hour"),
        unit(d.toMinutesPart(), "minute"), unit(d.toSecondsPart(), "second")).toList();
    int first = 0;
    while (first < units.size() && units.get(first).isEmpty()) {
      first++;
    }
    String length = first == units.size() ? "Less than a second"
        : String.join(" ", units.subList(first, Math.min(first + 2, units.size()))).strip();
    return length + (since.isNegative() ? " before " : " after ") + event;
  }

  private static String unit(long count, String name) {
    return count == 0 ? "" : count + " " + name + (count == 1 ? "" : "s");
  }
}
