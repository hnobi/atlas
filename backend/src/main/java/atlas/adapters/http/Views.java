package atlas.adapters.http;

import atlas.adapters.BookStore.GrantedBook;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.NamedDigest;
import atlas.application.BookService.RunDetail;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Response bodies. Amounts are strings, taken from the stored report and never recalculated. A value that
 * does not exist yet, or does not apply, is left out.
 */
final class Views {
  private static final ObjectMapper JSON = new ObjectMapper();

  private Views() {}

  record MeView(String subject) {}

  record BookView(UUID id, String organisation, String name, String currency, long revision, Set<String> roles) {
    static BookView of(GrantedBook b) {
      return new BookView(b.id(), b.organisation(), b.name(), "GBP", b.revision(), b.roles());
    }
  }

  record PageView<T>(List<T> items, String nextCursor) {}

  record ManifestView(UUID manifestId) {}

  record RunAcceptedView(UUID id, String statusUrl) {}

  record RunRow(UUID id, LocalDate openingDate, LocalDate closingDate, int revision, String job, String data,
      String risk, UUID supersedes, UUID supersededBy, boolean openingSuperseded, Instant recordedAt,
      String submittedBy) {
    static RunRow of(HistoryEntry r) {
      return new RunRow(r.runId(), r.openingSession(), r.closingSession(), r.revision(), r.jobState(), r.dataState(),
          r.riskState(), r.supersedes(), r.supersededBy(), r.openingSuperseded(), r.recordedAt().toInstant(),
          r.submittedBy());
    }
  }

  /** Which fields are present depends on the kind. */
  record ExceptionView(String id, String kind, String instrumentId, String limit, String actualPct, String item,
      String reason, String measure, String expected, String reported, String previousClose, String opening,
      String amountGbp, String atlasGbp, String externalGbp, String differenceGbp) {}

  record RunView(UUID id, LocalDate openingDate, LocalDate closingDate, Instant knowledgeCutoff, int revision,
      String job, String data, String risk, String review, UUID supersedes, UUID supersededBy,
      boolean openingSuperseded, Instant recordedAt, String submittedBy, String currency, String openingValue,
      String netFlow, String closingValue, String pnl, String externalValuation, String reason,
      List<ExceptionView> exceptions) {
    static RunView of(RunDetail detail) {
      HistoryEntry r = detail.run();
      JsonNode report = detail.result() == null ? JSON.createObjectNode() : read(detail.result().report());
      return new RunView(r.runId(), r.openingSession(), r.closingSession(), r.knowledgeCutoff().toInstant(),
          r.revision(), r.jobState(), r.dataState(), r.riskState(), "DRAFT", r.supersedes(), r.supersededBy(),
          r.openingSuperseded(), r.recordedAt().toInstant(), r.submittedBy(), "GBP", text(report, "opening_gbp"),
          text(report, "flow_gbp"), text(report, "closing_gbp"), text(report, "pnl_gbp"),
          text(report, "external_valuation"), text(report, "reason"), Views.exceptions(report));
    }
  }

  record HoldingView(String instrumentId, String units, String weightPct, String localDriversGbp) {}

  record DriversView(String market, String execution, String income, String fees, String currency, String residual) {}

  record InputsView(String manifestSha256, String buildVersion, UUID openedFrom, List<NamedDigest> files) {}

  /** The report is stored and never changes, so an exception's position is a stable ID within its run. */
  static List<ExceptionView> exceptions(JsonNode report) {
    List<ExceptionView> views = new ArrayList<>();
    for (JsonNode e : report.path("exceptions")) {
      String kind = text(e, "kind");
      views.add(new ExceptionView("x" + (views.size() + 1), kind, text(e, "id"),
          kind.equals("WEIGHT") ? text(report, "max_weight") : null, text(e, "actual_pct"), text(e, "item"),
          text(e, "reason"), text(e, "measure"), text(e, "expected"), text(e, "reported"),
          text(e, "previous_close"), text(e, "opening"), text(e, "amount_gbp"), text(e, "atlas_gbp"),
          text(e, "external_gbp"), text(e, "difference_gbp")));
    }
    return views;
  }

  static List<HoldingView> holdings(JsonNode report) {
    List<HoldingView> views = new ArrayList<>();
    report.path("holdings").properties().forEach(h -> views.add(new HoldingView(h.getKey(),
        text(h.getValue(), "units"), text(h.getValue(), "weight_pct"), text(h.getValue(), "local_drivers_gbp"))));
    return views;
  }

  static DriversView drivers(JsonNode report) {
    JsonNode d = report.path("drivers_gbp");
    return new DriversView(text(d, "market"), text(d, "execution"), text(d, "income"), text(d, "fees"),
        text(d, "currency"), text(report, "residual_gbp"));
  }

  static JsonNode read(String report) {
    try {
      return JSON.readTree(report);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("A stored report is not JSON", e);
    }
  }

  private static String text(JsonNode node, String field) {
    return node.path(field).asText(null);
  }
}
