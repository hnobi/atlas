package atlas.adapters.http;

import static atlas.domain.Decimals.display;

import atlas.adapters.BookStore.BookStatus;
import atlas.adapters.BookStore.GrantedBook;
import atlas.adapters.BookStore.ImportEntry;
import atlas.adapters.InvestigationStore.Note;
import atlas.adapters.InvestigationStore.Scenario;
import atlas.adapters.InstrumentStore;
import atlas.adapters.MappingStore;
import atlas.adapters.RateStore;
import atlas.adapters.ReviewStore.EarlierRejection;
import atlas.adapters.ReviewStore.Publication;
import atlas.adapters.RunStore.HistoryEntry;
import atlas.adapters.RunStore.NamedDigest;
import atlas.adapters.ScheduleStore.Incident;
import atlas.adapters.ScheduleStore.Kind;
import atlas.adapters.SourceStore.Strength;
import atlas.adapters.WorkspaceStore.Used;
import atlas.adapters.http.ApiErrors.ProblemView;
import atlas.application.BookService;
import atlas.application.BookService.BookOverview;
import atlas.application.BookService.Changes;
import atlas.application.BookService.RunDetail;
import atlas.application.BookService.SourceRow;
import atlas.application.InstrumentService;
import atlas.application.MappingService;
import atlas.application.RateService;
import atlas.application.ReviewService.Review;
import atlas.application.WorkspaceService.Checked;
import atlas.application.WorkspaceService.Detail;
import atlas.application.WorkspaceService.Overview;
import atlas.application.WorkspaceService.ReadExport;
import atlas.domain.Security;
import atlas.domain.Security.Name;
import atlas.ingestion.BatchManifest;
import atlas.ingestion.BatchResult;
import atlas.ingestion.Problem;
import atlas.ingestion.Role;
import atlas.ingestion.RunManifest;
import atlas.ingestion.ValidationResult;
import atlas.integration.Mapping;
import atlas.report.Comparison.Cell;
import atlas.report.Comparison.Figure;
import atlas.integration.Reading;
import atlas.report.Timing;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Response bodies. Amounts are strings, taken from the stored report and never recalculated. A value that
 * does not exist yet, or does not apply, is left out.
 */
final class Views {
  private static final ObjectMapper JSON = new ObjectMapper();

  private Views() {}

  record MeView(String subject) {}

  /** Attention counts current runs that failed, are blocked or invalid, or opened from a corrected close. */
  record StatusView(@Nullable LocalDate lastReadySession, @Nullable LocalDate latestSession, int attention,
      int waitingImports, int missingSessions, int alerts) {}

  /** The status is left out for someone who may only see published reports. */
  record BookView(UUID id, String organisation, String name, String currency, long revision, Set<String> roles,
      @Nullable StatusView status) {
    static BookView of(BookOverview o) {
      GrantedBook b = o.book();
      BookStatus s = o.status();
      return new BookView(b.id(), b.organisation(), b.name(), "GBP", b.revision(), b.roles(), s == null ? null
          : new StatusView(s.lastReadySession(), s.latestSession(), s.attention(), s.waitingImports(),
              s.missingSessions(), s.alerts()));
    }
  }

  record PageView<T>(List<T> items, @Nullable String nextCursor) {}

  /** An accepted import, with the latest run made from it. Repeated means that the same files were replaced before. */
  record ImportView(UUID manifestId, LocalDate openingDate, LocalDate closingDate, Instant knowledgeCutoff,
      String importedBy, Instant receivedAt, @Nullable UUID runId, boolean runSuperseded,
      boolean repeated, boolean sessionRemoved, @Nullable String reason) {
    static ImportView of(ImportEntry i) {
      return new ImportView(i.manifestId(), i.openingSession(), i.closingSession(), i.knowledgeCutoff().toInstant(),
          i.importedBy(), i.receivedAt().toInstant(), i.runId(), i.runSuperseded(), i.repeated(), i.sessionRemoved(),
          i.reason());
    }
  }

  /** The subject names the session, inbox folder, run or calendar it is about. */
  record IncidentView(UUID id, @Schema(allowableValues = {"MISSING_INPUT", "REFUSED_INPUT", "INBOX_UNAVAILABLE",
      "CALENDAR_ENDING", "CALCULATION_LATE", "CALCULATION_FAILED", "RUN_BLOCKED", "RUN_INVALID",
      "IMPORT_REFUSED", "RULES_REPLACED", "OPENING_SUPERSEDED", "IMPORT_WAITING"}) String kind,
      String subject, @Nullable LocalDate session, @Nullable UUID runId, Instant openedAt) {
    static IncidentView of(Incident i) {
      return new IncidentView(i.id(), i.kind().name(), i.subject(), i.session(), i.runId(),
          i.openedAt().toInstant());
    }
  }

  /** Apart from the others, because a page that was opened before there were any does not know these kinds. */
  record RateIncidentView(UUID id, @Schema(allowableValues = {"RATE_MISSING", "RATE_REPLACED"}) String kind,
      LocalDate session, @Nullable UUID runId, Instant openedAt) {
    static RateIncidentView of(Incident i) {
      return new RateIncidentView(i.id(), i.kind().name(), i.session(), i.runId(), i.openedAt().toInstant());
    }
  }

  /** A name in a file of this session that leads to no instrument. Apart from the others for the same reason. */
  record InstrumentIncidentView(UUID id, String subject, LocalDate session, Instant openedAt) {
    static InstrumentIncidentView of(Incident i) {
      return new InstrumentIncidentView(i.id(), i.subject(), i.session(), i.openedAt().toInstant());
    }
  }

  record WaitingView(List<LocalDate> missingSessions, List<ImportView> imports, List<IncidentView> incidents,
      List<RateIncidentView> rateIncidents, List<InstrumentIncidentView> instrumentIncidents) {
    static WaitingView of(BookService.Waiting w) {
      return new WaitingView(w.missingSessions(), w.imports().stream().map(ImportView::of).toList(),
          w.incidents().stream().filter(i -> !i.kind().aboutRates() && i.kind() != Kind.INSTRUMENT_UNKNOWN).map(IncidentView::of).toList(),
          w.incidents().stream().filter(i -> i.kind().aboutRates()).map(RateIncidentView::of).toList(),
          w.incidents().stream().filter(i -> i.kind() == Kind.INSTRUMENT_UNKNOWN).map(InstrumentIncidentView::of).toList());
    }
  }

  /** Values are in the order of the batch's columns. */
  record PreviewRow(int row, int line, List<String> values, List<String> errorColumns) {}

  /**
   * Row counts are left out if the file could not be read, because then they are unknown and not zero. So is whatever
   * the source did not state.
   */
  record PreviewBatch(String role, LocalDate session, String file, String producingSystem, String mappingVersion,
      List<String> basis, @Nullable String exportId, @Nullable Instant exportedAt, boolean statedComplete,
      @Nullable String completeConfirmedBy, @Nullable Integer rowsDeclared, @Nullable Integer rowsRead, @Nullable Integer rowsAccepted,
      @Nullable Integer rowsRejected, List<String> columns, List<PreviewRow> rows) {
    private static final int FIRST = 20;
    private static final int REJECTED = 100;

    static PreviewBatch of(ValidationResult set, BatchResult batch) {
      BatchManifest m = batch.manifest();
      if (batch.rows() == null) {
        return new PreviewBatch(m.role().name(), m.session(), m.file(), m.producingSystem(), m.mappingVersion(),
            List.of(), m.exportId(), m.exportedAt(), m.isStatedComplete(), m.completeConfirmedBy(), m.rowCount(), null, null, null, List.of(), List.of());
      }
      Map<Integer, List<Problem>> problems = set.rowProblems(batch);
      List<String> columns = batch.rows().stream().map(r -> List.copyOf(r.values().keySet()))
          .filter(k -> !k.isEmpty()).findFirst().orElse(List.of());
      // A rejected row far down the file must be visible too.
      List<PreviewRow> rows = Stream.concat(batch.rows().stream().limit(FIRST),
              batch.rows().stream().skip(FIRST).filter(r -> problems.containsKey(r.number())).limit(REJECTED))
          .map(r -> new PreviewRow(r.number(), r.line(), List.copyOf(r.values().values()),
              problems.getOrDefault(r.number(), List.of()).stream().map(Problem::column)
                  .filter(Objects::nonNull).distinct().toList())).toList();
      List<String> basis = batch.rows().stream().map(r -> r.values().get("basis")).filter(Objects::nonNull)
          .distinct().toList();
      return new PreviewBatch(m.role().name(), m.session(), m.file(), m.producingSystem(), m.mappingVersion(), basis,
          m.exportId(), m.exportedAt(), m.isStatedComplete(), m.completeConfirmedBy(), m.rowCount(), batch.rows().size(), batch.rows().size() - problems.size(), problems.size(), columns, rows);
    }
  }

  /** What an import would do. Only an accepted set can be imported. */
  record PreviewView(boolean accepted, String organisation, String book, LocalDate openingDate, LocalDate closingDate,
      Instant knowledgeCutoff, String timeZone, String profile, int excludedEvents, List<PreviewBatch> batches,
      List<ProblemView> problems) {
    static PreviewView of(ValidationResult set) {
      return of(set, Map.of());
    }

    static PreviewView of(ValidationResult set, Map<String, List<Integer>> origins) {
      RunManifest m = set.manifest();
      return new PreviewView(set.accepted(), m.organisation(), m.book(), m.openingSession(), m.closingSession(),
          m.knowledgeCutoff(), set.calendar().zone().getId(), set.mandate().profile().name(), set.excluded().size(),
          set.batches().stream().map(b -> PreviewBatch.of(set, b)).toList(),
          set.problems().stream().map(p -> ProblemView.of(p, origins)).toList());
    }
  }

  record ManifestView(UUID manifestId) {}

  record FileAddedView(UUID fileId) {}

  record OpenSessionView(LocalDate closingDate, int files) {}

  /** The next session is left out if nothing was imported before or the calendar ends. */
  record SessionsView(@Nullable LocalDate next, List<OpenSessionView> open) {
    static SessionsView of(Overview o) {
      return new SessionsView(o.next(),
          o.open().stream().map(w -> new OpenSessionView(w.closingSession(), w.files())).toList());
    }
  }

  /**
   * How a file in another layout was read. Not current means that another version of the mapping or of an instrument
   * is in use now. Instruments are the versions that were found by their identifiers.
   */
  record FileReadingView(String mapping, int rowsSent, int rowsRejected, boolean current, List<String> instruments) {}

  record MadeRow(List<String> values) {}

  record CauseView(@Nullable String column, String message) {}

  /** Values are in the order of the columns. Skipped is the reason why a row such as a total makes nothing. */
  record ReadRowView(int row, int line, List<String> cells, List<MadeRow> made, List<CauseView> causes,
      @Nullable String skipped) {}

  /**
   * Both kinds of columns are in the order of their files. The rows are the first ones, and after them every one that
   * was rejected or skipped, up to a limit.
   */
  record ReadingView(String mapping, String source, List<String> originalColumns, List<String> unusedColumns,
      List<String> columns, int rowsSent, int rowsRejected, int rowsSkipped, int rowsMade, List<ReadRowView> rows) {
    private static final int FIRST = 10;
    private static final int OTHERS = 100;

    static ReadingView of(ReadExport read) {
      Reading r = read.reading();
      List<String> columns = read.mapping().columns();
      List<ReadRowView> rows = Stream.concat(r.rows().stream().limit(FIRST), r.rows().stream().skip(FIRST)
              .filter(x -> !x.causes().isEmpty() || x.skipped() != null).limit(OTHERS))
          .map(x -> new ReadRowView(x.number(), x.line(), x.cells(),
              x.results().stream().map(m -> new MadeRow(columns.stream().map(m::get).toList())).toList(),
              x.causes().stream().map(c -> new CauseView(c.column(), c.message())).toList(), x.skipped())).toList();
      return new ReadingView(read.mapping().label(), read.mapping().source(), r.columns(), r.unused(), columns,
          r.dataRows(), r.rejected().size(), r.skipped().size(), r.origins().size(), rows);
    }
  }

  record NamedValue(String column, String value) {}

  /** The row of the export that a row was made from. */
  record OriginalRowView(@Nullable String file, String mapping, int row, int line, List<NamedValue> values) {}

  /** One row behind a figure. The original is left out if the file arrived as it is. */
  record SourceRowView(String file, String role, LocalDate session, String producingSystem, int row, int line,
      List<NamedValue> values, @Nullable OriginalRowView original) {
    static SourceRowView of(SourceRow r, int row) {
      BatchManifest m = r.file();
      return new SourceRowView(m.file(), m.role().name(), m.session(), m.producingSystem(), row, r.line(),
          r.values().entrySet().stream().map(e -> new NamedValue(e.getKey(), e.getValue())).toList(),
          r.original() == null ? null : new OriginalRowView(m.originalName(), m.mappingVersion(),
              r.original().number(), r.original().line(),
              IntStream.range(0, Math.min(r.originalColumns().size(), r.original().cells().size()))
                  .mapToObj(i -> new NamedValue(r.originalColumns().get(i), r.original().cells().get(i))).toList()));
    }
  }

  record MappingOptionView(String name, String version, String source, String role) {}

  /** The source's statements are left out until somebody enters them. */
  record SessionFileView(UUID id, String name, String sha256, String uploadedBy, Instant receivedAt,
      @Nullable Instant arrivedBefore, @Nullable String producingSystem, @Nullable String exportId,
      @Nullable Instant exportedAt, @Nullable Integer rowCount, boolean complete,
      @Nullable String completeConfirmedBy, @Nullable FileReadingView reading) {
    static @Nullable SessionFileView of(@Nullable Used u) {
      return u == null ? null : new SessionFileView(u.file().id(), u.file().name(), u.file().sha256(),
          u.file().uploadedBy(), u.file().receivedAt(), u.file().arrivedBefore(), u.declaration().producingSystem(),
          u.declaration().exportId(), u.declaration().exportedAt(), u.declaration().rowCount(),
          u.declaration().complete(), u.declaration().completeConfirmedBy(), u.read() == null ? null
              : new FileReadingView(u.read().mapping(), u.read().rowsSent(), u.read().rowsRejected(), u.read().current(),
                  u.read().instruments()));
    }
  }

  /** One file the session needs. The name is the one it gets in the import. */
  record SessionPlaceView(@Schema(allowableValues = {"INSTRUMENTS", "OPENING_POSITIONS", "OPENING_CASH", "ACTIVITY", "CONTROL_POSITIONS", "CONTROL_CASH", "PRICES", "FX", "ACTIONS", "EXTERNAL_VALUATION"}) String role,
      LocalDate session, String importName, @Nullable SessionFileView file) {}

  record SourceOptionView(String name, List<String> roles) {}

  record SessionFilesView(LocalDate openingDate, LocalDate closingDate, String version, boolean ready, boolean checked,
      List<SessionPlaceView> places, List<SourceOptionView> sources, List<MappingOptionView> mappings) {
    static SessionFilesView of(Detail d) {
      return new SessionFilesView(d.opening(), d.closing(), "\"" + d.version() + "\"", d.ready(), d.checked(),
          d.places().stream().map(p -> new SessionPlaceView(p.slot().role().name(), p.slot().session(),
              p.slot().fileName(), SessionFileView.of(p.used()))).toList(),
          d.sources().stream().map(s -> new SourceOptionView(s.name(), s.roles().stream().map(Enum::name).toList()))
              .toList(),
          d.mappings().stream().map(m -> new MappingOptionView(m.name(), m.version(), m.source(), m.role().name()))
              .toList());
    }
  }

  /** A version that was never activated is a draft. */
  record MappingVersionView(String name, String version, String source, String role, String editedBy, Instant editedAt,
      @Nullable String activatedBy, @Nullable Instant activatedAt, @Nullable String evidence, boolean active) {
    static MappingVersionView of(MappingStore.Entry e) {
      return new MappingVersionView(e.mapping().name(), e.mapping().version(), e.mapping().source(),
          e.mapping().role().name(), e.editedBy(), e.editedAt(), e.activatedBy(), e.activatedAt(), e.evidence(), e.active());
    }
  }

  /** Choices are the values that Atlas knows for this column, or empty if it takes any text. */
  record FieldView(String name, @Schema(allowableValues = {"TEXT", "NUMBER", "DATE", "TIME", "EVENT_ID", "SEQUENCE"}) String kind,
      List<String> choices, @Schema(description = "A mapping has all optional columns of its input or none") boolean optional) {}

  record InputView(String role, List<FieldView> fields) {}

  /** May change is false if the person does not have the Operations role on every book of the organisation. */
  record MappingsView(List<MappingVersionView> items, List<SourceOptionView> sources, List<InputView> inputs,
      boolean mayChange) {
    static MappingsView of(MappingService.Listing l) {
      return new MappingsView(l.entries().stream().map(MappingVersionView::of).toList(),
          l.sources().stream().map(s -> new SourceOptionView(s.name(), s.roles().stream().map(Enum::name).toList())).toList(),
          Arrays.stream(Role.values()).map(r -> new InputView(r.name(), Mapping.fields(r).stream()
              .map(f -> new FieldView(f.name(), f.kind().name(), f.choices(), f.optional())).toList())).toList(), l.mayChange());
    }
  }

  /** The definition is the JSON text as it was saved. */
  record MappingView(MappingVersionView version, String definition, boolean mayChange) {}

  /** Different values in the order of the export, and whether there are more of them. */
  record SampleColumnView(String name, List<String> values, boolean more) {}

  /** The problem says why the mapping cannot be used yet. If there is none, the reading says what it made. */
  record MappingTestView(List<SampleColumnView> columns, int rows, @Nullable String problem, @Nullable ReadingView reading) {
    static MappingTestView of(MappingService.Tested t) {
      return new MappingTestView(t.sample().columns().stream()
          .map(c -> new SampleColumnView(c.name(), c.values(), c.more())).toList(), t.sample().rows(), t.problem(),
          t.read() == null ? null : ReadingView.of(t.read()));
    }
  }

  /** The price unit is the currency, or GBX for prices in pence. Exactly one listing is the primary one. */
  record ListingView(String venue, String currency, String priceUnit, boolean primary) {}

  /** A ticker has a venue, and a source code has a source. Both days count. */
  record IdentifierView(@Schema(allowableValues = {"ISIN", "TICKER", "FIGI", "SOURCE_CODE"}) String scheme, String value,
      @Nullable String venue, @Nullable String source, LocalDate validFrom, @Nullable LocalDate validTo) {}

  /** Nobody uses a version before somebody has confirmed it. */
  record InstrumentVersionView(int version, String name, @Schema(allowableValues = {"EQUITY", "ETF"}) String assetClass,
      String issuer, @Nullable String country, List<ListingView> listings, List<IdentifierView> identifiers,
      String proposedBy, Instant proposedAt, @Nullable String confirmedBy, @Nullable Instant confirmedAt,
      @Nullable String evidence) {
    static InstrumentVersionView of(InstrumentStore.Entry e) {
      Security s = e.version().security();
      InstrumentStore.Confirmation k = e.confirmation();
      return new InstrumentVersionView(e.version().number(), s.name(), s.assetClass().name(), s.issuer(), s.country(),
          s.listings().stream().map(l -> new ListingView(l.venue(), l.currency(), l.priceUnit(), l.primary())).toList(),
          s.identifiers().stream().map(i -> new IdentifierView(i.name().scheme().name(), i.name().value(),
              i.name().venue(), i.name().source(), i.validFrom(), i.validTo())).toList(),
          e.proposedBy(), e.proposedAt(), k == null ? null : k.by(), k == null ? null : k.at(), k == null ? null : k.evidence());
    }
  }

  /** Current is the version in use, and proposed a later one that waits for another person. */
  record InstrumentItemView(String instrumentId, @Nullable InstrumentVersionView current,
      @Nullable InstrumentVersionView proposed) {
    static InstrumentItemView of(InstrumentService.Item i) {
      return new InstrumentItemView((i.current() == null ? i.proposed() : i.current()).version().security().id(),
          i.current() == null ? null : InstrumentVersionView.of(i.current()),
          i.proposed() == null ? null : InstrumentVersionView.of(i.proposed()));
    }
  }

  /** A name in a file of an open session. Found means that an instrument has it now, so the file can be read again. */
  record UnknownInstrumentView(@Schema(allowableValues = {"ISIN", "TICKER", "FIGI", "SOURCE_CODE"}) String scheme,
      String value, @Nullable String venue, @Nullable String source, LocalDate day, LocalDate session, String file,
      boolean found) {
    static UnknownInstrumentView of(InstrumentService.Unknown u) {
      Name n = u.waiting().name();
      return new UnknownInstrumentView(n.scheme().name(), n.value(), n.venue(), n.source(), u.waiting().day(),
          u.waiting().session(), u.waiting().file(), u.found());
    }
  }

  /** May change is false if the person does not have the Operations role on every book of the organisation. */
  record InstrumentsView(List<InstrumentItemView> items, List<UnknownInstrumentView> unknown, List<String> sources,
      boolean mayChange) {
    static InstrumentsView of(InstrumentService.Overview o) {
      return new InstrumentsView(o.items().stream().map(InstrumentItemView::of).toList(),
          o.unknown().stream().map(UnknownInstrumentView::of).toList(), o.sources(), o.mayChange());
    }
  }

  /** The latest version comes first. */
  record InstrumentView(String instrumentId, List<InstrumentVersionView> versions, boolean mayChange) {
    static InstrumentView of(InstrumentService.History h) {
      return new InstrumentView(h.versions().getFirst().version().security().id(),
          h.versions().stream().map(InstrumentVersionView::of).toList(), h.mayChange());
    }
  }

  record SessionCheckView(String version, PreviewView preview) {
    static SessionCheckView of(Checked c) {
      return new SessionCheckView("\"" + c.version() + "\"", PreviewView.of(c.set(), c.origins()));
    }
  }

  record RunAcceptedView(UUID id, String statusUrl) {}

  /**
   * The cutoff is declared by the source. Atlas recorded the other times itself, and one it has no record of is left
   * out. The delay is an ISO 8601 duration from the cutoff to the arrival of the files, negative if they came first. It
   * informs only, and does not show what was known at the cutoff.
   */
  record TimingView(Instant declaredCutoff, @Nullable Instant ingestedAt, @Nullable String ingestionDelay,
      @Nullable String ingestionDelayText, @Nullable Instant calculatedAt) {
    static TimingView of(HistoryEntry run) {
      Timing t = Timing.of(run);
      return new TimingView(t.declaredCutoff(), t.ingestedAt(), t.delay() == null ? null : t.delay().toString(),
          t.delayText(), t.calculatedAt());
    }
  }

  /** The manifest ID is left out for a run submitted from the command line. */
  record RunRow(UUID id, @Nullable UUID manifestId, LocalDate openingDate, LocalDate closingDate,
      Instant knowledgeCutoff, int revision,
      @Schema(allowableValues = {"QUEUED", "RUNNING", "SUCCEEDED", "FAILED"}) String job,
      @Schema(allowableValues = {"INVALID", "BLOCKED", "READY_FOR_REVIEW"}) @Nullable String data,
      @Schema(allowableValues = {"UNAVAILABLE", "PROVISIONAL", "CLEAR", "BREACH"}) @Nullable String risk,
      @Schema(allowableValues = {"DRAFT", "SUBMITTED", "REJECTED", "APPROVED", "PUBLISHED"}) String review,
      @Nullable UUID supersedes, @Nullable UUID supersededBy, boolean openingSuperseded, boolean openingRejected, boolean rulesReplaced,
      boolean sessionRemoved, boolean rateReplaced, Instant recordedAt,
      int method, String submittedBy, TimingView timing) {
    static RunRow of(HistoryEntry r, boolean rateReplaced) {
      return new RunRow(r.runId(), r.manifestId(), r.openingSession(), r.closingSession(),
          r.knowledgeCutoff().toInstant(), r.revision(), r.jobState(), r.dataState(), r.riskState(),
          r.reviewState(), r.supersedes(), r.supersededBy(), r.openingSuperseded(), r.openingRejected(), r.rulesReplaced(), r.sessionRemoved(), rateReplaced, r.recordedAt().toInstant(),
          r.method(), r.submittedBy(), TimingView.of(r));
    }
  }

  /** Which fields are present depends on the kind. */
  record ExceptionView(String id, String kind, @Nullable String instrumentId, @Nullable String limit,
      @Nullable String actualPct, @Nullable String item, @Nullable String reason, @Nullable String measure,
      @Nullable String expected, @Nullable String reported, @Nullable String previousClose,
      @Nullable String opening, @Nullable String amountGbp, @Nullable String atlasGbp,
      @Nullable String externalGbp, @Nullable String differenceGbp, @Nullable String difference,
      @Nullable String assignee, @Nullable String currency) {}

  record RunView(UUID id, LocalDate openingDate, LocalDate closingDate, Instant knowledgeCutoff, int revision,
      @Schema(allowableValues = {"QUEUED", "RUNNING", "SUCCEEDED", "FAILED"}) String job,
      @Schema(allowableValues = {"INVALID", "BLOCKED", "READY_FOR_REVIEW"}) @Nullable String data,
      @Schema(allowableValues = {"UNAVAILABLE", "PROVISIONAL", "CLEAR", "BREACH"}) @Nullable String risk,
      @Schema(allowableValues = {"DRAFT", "SUBMITTED", "REJECTED", "APPROVED", "PUBLISHED"}) String review, @Nullable UUID supersedes,
      @Nullable UUID supersededBy, boolean openingSuperseded, boolean openingRejected, boolean rulesReplaced,
      boolean sessionRemoved, Instant recordedAt, int method, String submittedBy, TimingView timing,
      @Nullable UUID openedFrom, String currency, @Nullable String openingValue, @Nullable String netFlow,
      @Nullable String closingValue, @Nullable String pnl, @Nullable String externalValuation, @Nullable String reason,
      List<ExceptionView> exceptions, List<LargeFlowView> largeFlows, @Nullable EvidenceView evidence,
      @Nullable RateGapView rateGap, List<StrengthView> independence, List<UnstatedView> unstated,
      List<ReplacedRateView> replacedRates, @Nullable CurrenciesView currencies) {
    static RunView of(RunDetail detail) {
      HistoryEntry r = detail.run();
      JsonNode report = detail.result() == null ? JSON.createObjectNode() : read(detail.result().report());
      return new RunView(r.runId(), r.openingSession(), r.closingSession(), r.knowledgeCutoff().toInstant(),
          r.revision(), r.jobState(), r.dataState(), r.riskState(), r.reviewState(), r.supersedes(), r.supersededBy(),
          r.openingSuperseded(), r.openingRejected(), r.rulesReplaced(), r.sessionRemoved(), r.recordedAt().toInstant(), r.method(), r.submittedBy(), TimingView.of(r), r.previousRunId(),
          "GBP", text(report, "opening_gbp"),
          text(report, "flow_gbp"), text(report, "closing_gbp"), text(report, "pnl_gbp"),
          text(report, "external_valuation"), text(report, "reason"), Views.exceptions(report, detail.owners()),
          Views.largeFlows(report), EvidenceView.of(report.path("evidence")),
          RateGapView.of(report.path("fx_fixing_to_close")), detail.strengths().stream().map(StrengthView::of).toList(),
          UnstatedView.of(detail.manifest()), detail.replacedRates().stream().map(ReplacedRateView::of).toList(),
          CurrenciesView.of(report));
    }
  }

  /** A rate in the files of a run that the provider has changed since. One euro in the quote currency. */
  record ReplacedRateView(LocalDate day, String currency, String used, String now, Instant changedAt) {
    static ReplacedRateView of(RateStore.Replaced r) {
      return new ReplacedRateView(r.day(), r.quote(), r.used().toPlainString(), r.now().toPlainString(),
          r.changedAt().toInstant());
    }
  }

  /** The observation time is left out if the provider's answer did not state it. */
  record RateVersionView(String rate, int version, @Nullable Instant observedAt, Instant recordedAt) {
    static RateVersionView of(RateStore.Observation o) {
      return new RateVersionView(o.rate().toPlainString(), o.version(),
          o.observedAt() == null ? null : o.observedAt().toInstant(), o.recordedAt().toInstant());
    }
  }

  /** One euro in this currency. Replaced are the earlier versions, oldest first. */
  record RateView(String currency, RateVersionView current, List<RateVersionView> replaced) {
    static RateView of(String currency, List<RateStore.Observation> versions) {
      List<RateVersionView> all = versions.stream().map(RateVersionView::of).toList();
      return new RateView(currency, all.getLast(), all.subList(0, all.size() - 1));
    }
  }

  /** A day without a rate says why. */
  record RateDayView(LocalDate day,
      @Schema(allowableValues = {"PUBLISHED", "CLOSED", "MISSING", "NOT_DUE", "NOT_COLLECTED"}) String state,
      List<RateView> rates) {
    static RateDayView of(RateService.Day d) {
      return new RateDayView(d.day(), d.state().name(),
          d.rates().entrySet().stream().map(e -> RateView.of(e.getKey(), e.getValue())).toList());
    }
  }

  record RateDownloadView(Instant plannedAt,
      @Schema(allowableValues = {"QUEUED", "RUNNING", "SUCCEEDED", "FAILED"}) String state, int attempts,
      @Nullable String error) {
    static RateDownloadView of(RateStore.LastDownload d) {
      return new RateDownloadView(d.plannedAt().toInstant(), d.state(), d.attempts(), d.error());
    }
  }

  /** The first day is left out if nothing is collected now. */
  record RatesView(String provider, List<String> currencies, @Nullable LocalDate firstDay, LocalDate from,
      LocalDate to, List<RateDayView> days, @Nullable RateDownloadView lastDownload) {
    static RatesView of(RateService.Rates r) {
      return new RatesView(RateStore.PROVIDER, RateService.CURRENCIES, r.firstDay(), r.from(), r.to(),
          r.days().stream().map(RateDayView::of).toList(), r.last() == null ? null : RateDownloadView.of(r.last()));
    }
  }

  /** An exact or rounded amount with its currency, so no field has to have one in its name. */
  record MoneyView(String amount, String currency) {}

  /** What a change of the exchange rate did to the value in one currency at the opening. */
  record CurrencyEffectView(MoneyView opening, MoneyView effect) {}

  /** Nothing was fixed on the day of the session, so the FX policy takes the rate of an earlier one. */
  record CarriedRateView(LocalDate session, String currency, LocalDate fixedOn, int ageDays) {}

  record LateRateView(LocalDate session, String currency, String publishedAfter) {}

  record FxPolicyChangeView(String setting, String before, String after) {}

  /** A balance that the opening book does not have is left out, and so is an overdraft that the mandate does not allow. */
  record CashBalanceView(String currency, @Nullable String opening, String expected, @Nullable String overdraft) {}

  /** Left out for methods 1 and 2, which know neither an FX policy nor a second currency. */
  record CurrenciesView(List<CurrencyEffectView> effects, List<CarriedRateView> carriedRates,
      List<LateRateView> lateRates, List<FxPolicyChangeView> policyChanges, List<CashBalanceView> cash) {
    static @Nullable CurrenciesView of(JsonNode report) {
      if (!report.has("currency_effects")) {
        return null;
      }
      List<CurrencyEffectView> effects = new ArrayList<>();
      report.get("currency_effects").forEach(e -> effects.add(new CurrencyEffectView(
          new MoneyView(text(e, "opening"), text(e, "currency")), new MoneyView(text(e, "effect"), text(e, "base_currency")))));
      List<CarriedRateView> carried = new ArrayList<>();
      report.get("carried_rates").forEach(r -> carried.add(new CarriedRateView(LocalDate.parse(text(r, "session")),
          text(r, "currency"), LocalDate.parse(text(r, "fixed_on")), r.get("age_days").asInt())));
      List<LateRateView> late = new ArrayList<>();
      report.get("late_rates").forEach(r -> late.add(new LateRateView(LocalDate.parse(text(r, "session")),
          text(r, "currency"), Timing.words(Duration.parse(text(r, "published_after")), "the fixing"))));
      List<FxPolicyChangeView> changes = new ArrayList<>();
      report.get("fx_policy_changes").forEach(
          c -> changes.add(new FxPolicyChangeView(text(c, "setting"), text(c, "before"), text(c, "after"))));
      List<CashBalanceView> cash = new ArrayList<>();
      report.path("cash").forEach(c -> cash.add(new CashBalanceView(text(c, "currency"), text(c, "opening"),
          text(c, "expected"), text(c, "overdraft"))));
      return new CurrenciesView(effects, carried, late, changes, cash);
    }
  }

  /** A contribution or withdrawal above the threshold of the policy. Method 1 has none, so it lists none. */
  record LargeFlowView(String eventId, String amountUsd, String openingPct, String currency, String amount) {}

  /** What each check rests on. DECLARED means that the sender names another system and nobody confirmed it. */
  record EvidenceView(@Schema(allowableValues = {"DECLARED"}) String units,
      @Schema(allowableValues = {"DECLARED"}) String cash,
      @Schema(allowableValues = {"MISSING", "SHARED_SOURCE", "DECLARED"}) String externalValuation) {
    /** Left out for a run of method 1, which does not state it. */
    static @Nullable EvidenceView of(JsonNode evidence) {
      return evidence.isMissingNode() ? null
          : new EvidenceView(text(evidence, "units"), text(evidence, "cash"), text(evidence, "external_valuation"));
    }
  }

  /** What a check rested on when the run was calculated. The second pair is given if that has changed since. */
  record StrengthView(@Schema(allowableValues = {"UNITS", "CASH", "EXTERNAL_VALUATION"}) String check,
      @Schema(allowableValues = {"INDEPENDENT", "SHARED_SOURCE", "SAME_PARTY", "UNKNOWN", "MISSING"}) String level,
      String reason,
      @Schema(allowableValues = {"INDEPENDENT", "SHARED_SOURCE", "SAME_PARTY", "UNKNOWN", "MISSING"}) @Nullable String levelNow,
      @Nullable String reasonNow) {
    static StrengthView of(Strength s) {
      return new StrengthView(s.then().fact().name(), s.then().level().name(), s.then().reason(),
          s.now() == null ? null : s.now().level().name(), s.now() == null ? null : s.now().reason());
    }
  }

  /** A file whose source left something out. Without an export time nobody can tell whether it was exported too early. */
  record UnstatedView(@Schema(allowableValues = {"INSTRUMENTS", "OPENING_POSITIONS", "OPENING_CASH", "ACTIVITY", "CONTROL_POSITIONS", "CONTROL_CASH", "PRICES", "FX", "ACTIONS", "EXTERNAL_VALUATION"}) String role,
      LocalDate session, boolean exportTime, boolean rowCount, @Nullable String completeConfirmedBy) {
    static List<UnstatedView> of(RunManifest m) {
      return m.batches().stream().map(b -> new UnstatedView(b.role().name(), b.session(), b.exportedAt() == null,
              b.rowCount() == null, b.completeConfirmedBy()))
          .filter(u -> u.exportTime() || u.rowCount() || u.completeConfirmedBy() != null).toList();
    }
  }

  /** From the rate fixing to the close of each session, exactly and in words. Negative if the rates came later. */
  record RateGapView(String opening, String openingText, String closing, String closingText) {
    /** Left out for a run of method 1, whose rates may come from two fixings. */
    static @Nullable RateGapView of(JsonNode gap) {
      return gap.isMissingNode() ? null : new RateGapView(text(gap, "opening"), beforeClose(gap, "opening"),
          text(gap, "closing"), beforeClose(gap, "closing"));
    }

    private static String beforeClose(JsonNode gap, String session) {
      return Timing.words(Duration.parse(text(gap, session)).negated(), "the close");
    }
  }

  record ReasonView(String code, String message) {}

  /** Allowed if there are no reasons against it. */
  record DecisionView(
      @Schema(allowableValues = {"SUBMIT", "REJECT", "APPROVE", "PUBLISH"}) String action, boolean allowed,
      List<ReasonView> reasons) {}

  record ReviewEventView(UUID id, @Schema(allowableValues = {"SUBMIT", "REJECT", "APPROVE"}) String action,
      String actor, @Nullable String comment, List<String> acknowledgedBreachIds, Instant decidedAt) {}

  /** The replacement is a later revision's publication. Superseded without one means it is not published yet. */
  record PublicationView(UUID id, UUID runId, LocalDate openingDate, LocalDate closingDate, int revision,
      @Schema(allowableValues = {"CLEAR", "BREACH"}) String risk, String jsonSha256, String htmlSha256,
      String approvedBy, String publishedBy, Instant publishedAt, boolean superseded, @Nullable UUID replacementId,
      boolean openingSuperseded, boolean openingRejected, boolean rulesReplaced, boolean sessionRemoved) {
    static PublicationView of(Publication p) {
      return new PublicationView(p.id(), p.runId(), p.openingSession(), p.closingSession(), p.revision(),
          p.riskState(), p.jsonSha256(), p.htmlSha256(), p.approvedBy(), p.publishedBy(),
          p.publishedAt().toInstant(), p.superseded(), p.replacement(), p.openingSuperseded(), p.openingRejected(),
          p.rulesReplaced(), p.sessionRemoved());
    }
  }

  /** Left out once an earlier revision was approved after it. */
  record EarlierRejectionView(UUID runId, int revision, String actor, String comment, Instant decidedAt) {
    static @Nullable EarlierRejectionView of(@Nullable EarlierRejection e) {
      return e == null ? null
          : new EarlierRejectionView(e.runId(), e.revision(), e.actor(), e.comment(), e.decidedAt().toInstant());
    }
  }

  record ReviewView(@Schema(allowableValues = {"DRAFT", "SUBMITTED", "REJECTED", "APPROVED", "PUBLISHED"}) String review,
      String version, List<DecisionView> decisions, List<ReviewEventView> events,
      @Nullable PublicationView publication, boolean openingUnreviewed, @Nullable String laterPolicy,
      @Nullable EarlierRejectionView earlierRejection) {
    static ReviewView of(Review r) {
      return new ReviewView(r.run().reviewState(), "\"" + r.version() + "\"",
          r.options().stream().map(o -> new DecisionView(o.decision().name(), o.reasons().isEmpty(),
              o.reasons().stream().map(x -> new ReasonView(x.code(), x.message())).toList())).toList(),
          r.events().stream().map(e -> new ReviewEventView(e.id(), e.action(), e.actor(), e.comment(),
              e.acknowledged(), e.decidedAt().toInstant())).toList(),
          r.publication() == null ? null : PublicationView.of(r.publication()),
          r.run().openingUnreviewed(), r.laterPolicy(), EarlierRejectionView.of(r.earlierRejection()));
    }
  }

  record DriversView(String market, String execution, String income, String fees, @Nullable String interest,
      @Nullable String taxes, @Nullable String conversion, String currency, String residual) {}

  record NoteView(UUID id, @Schema(allowableValues = {"COMMENT", "ASSIGNMENT"}) String kind, String actor,
      @Nullable String text, @Nullable String assignee, Instant recordedAt) {
    static NoteView of(Note n) {
      return new NoteView(n.id(), n.kind(), n.actor(), n.body(), n.assignee(), n.recordedAt().toInstant());
    }
  }

  /** The version is the ETag to send back as If-Match when assigning. */
  record InvestigationView(ExceptionView exception, @Nullable String assignee, List<NoteView> notes,
      List<String> assignees, String version) {}

  record NoteAddedView(UUID id) {}

  record ScenarioView(UUID id, UUID runId, String equityShock, String usdInGbpShock, String baselineGbp,
      String equityEffectGbp, String currencyEffectGbp, String stressedGbp, String changeGbp, boolean provisional,
      String modelVersion, String createdBy, Instant createdAt) {
    static ScenarioView of(Scenario s, boolean provisional) {
      return new ScenarioView(s.id(), s.runId(), s.shocks().equity().toPlainString(),
          s.shocks().usdInGbp().toPlainString(), display(s.result().baselineGbp()),
          display(s.result().equityEffectGbp()), display(s.result().currencyEffectGbp()),
          display(s.result().stressedGbp()), display(s.result().changeGbp()), provisional, s.modelVersion(),
          s.createdBy(), s.createdAt().toInstant());
    }
  }

  /** The import is left out for a run submitted from the command line. */
  record ChangesView(RunRow before, RunRow after, @Nullable ImportView beforeImport,
      @Nullable ImportView afterImport, List<Cell> inputs, List<Figure> policy, List<Figure> outputs) {
    static ChangesView of(Changes c) {
      return new ChangesView(RunRow.of(c.before().run(), !c.before().replacedRates().isEmpty()),
          RunRow.of(c.after().run(), !c.after().replacedRates().isEmpty()),
          c.beforeImport() == null ? null : ImportView.of(c.beforeImport()),
          c.afterImport() == null ? null : ImportView.of(c.afterImport()), c.inputs(), c.policy(), c.outputs());
    }
  }

  record InputsView(String manifestSha256, String buildVersion, @Nullable UUID openedFrom, List<NamedDigest> files) {}

  /** The report is stored and never changes, so an exception's position is a stable ID within its run. */
  static List<ExceptionView> exceptions(JsonNode report, Map<String, String> owners) {
    List<ExceptionView> views = new ArrayList<>();
    for (JsonNode e : report.path("exceptions")) {
      String kind = text(e, "kind");
      String id = "x" + (views.size() + 1);
      String expected = text(e, "expected");
      String reported = text(e, "reported");
      views.add(new ExceptionView(id, kind, text(e, "id"),
          kind.equals("WEIGHT") ? text(report, "max_weight") : null, text(e, "actual_pct"), text(e, "item"),
          text(e, "reason"), text(e, "measure"), expected, reported,
          text(e, "previous_close"), text(e, "opening"), text(e, "amount_gbp"), text(e, "atlas_gbp"),
          text(e, "external_gbp"), text(e, "difference_gbp"),
          expected == null || reported == null ? null
              : new BigDecimal(expected).subtract(new BigDecimal(reported)).toPlainString(),
          owners.get(id), text(e, "currency")));
    }
    return views;
  }

  private static List<LargeFlowView> largeFlows(JsonNode report) {
    List<LargeFlowView> views = new ArrayList<>();
    report.path("large_flows").forEach(f ->
        views.add(new LargeFlowView(text(f, "event_id"), text(f, "amount_usd"), text(f, "opening_pct"),
            f.path("currency").asText("USD"), text(f, f.has("amount") ? "amount" : "amount_usd"))));
    return views;
  }

  static DriversView drivers(JsonNode report) {
    JsonNode d = report.path("drivers_gbp");
    return new DriversView(text(d, "market"), text(d, "execution"), text(d, "income"), text(d, "fees"),
        text(d, "interest"), text(d, "taxes"), text(d, "conversion"), text(d, "currency"), text(report, report.has("residual_gbp") ? "residual_gbp" : "arithmetic_check_gbp"));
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
