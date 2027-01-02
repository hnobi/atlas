package atlas.ingestion;

import atlas.domain.TradingCalendar;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Accepted means the inputs are well formed and complete. It says nothing about whether they reconcile. */
public record ValidationResult(
    RunManifest manifest,
    TradingCalendar calendar,
    Mandate mandate,
    @Nullable FxPolicies fxPolicies,
    List<BatchResult> batches,
    List<ExcludedEvent> excluded,
    List<Problem> problems) {
  public ValidationResult {
    batches = List.copyOf(batches);
    excluded = List.copyOf(excluded);
    problems = List.copyOf(problems);
  }

  public boolean accepted() {
    return problems.isEmpty();
  }

  /** The problems tied to a row of one file, by row number. */
  public Map<Integer, List<Problem>> rowProblems(BatchResult batch) {
    return problems.stream()
        .filter(p -> p.row() != null && batch.manifest().file().equals(p.file()))
        .collect(Collectors.groupingBy(Problem::row));
  }
}
