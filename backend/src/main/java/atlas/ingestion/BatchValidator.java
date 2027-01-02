package atlas.ingestion;

import static atlas.domain.InvalidInputException.require;

import atlas.domain.Currency;
import atlas.domain.InvalidInputException;
import atlas.domain.Money;
import atlas.domain.QuotationUnit;
import atlas.domain.Quote;
import atlas.domain.TradingCalendar;
import atlas.ingestion.ExcludedEvent.Reason;
import atlas.ingestion.Problem.Code;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Checks one batch set against the input contract in docs/02-data.md section 8. It reports every problem it
 * can find rather than stopping at the first. An unusable manifest, calendar or policy stops it at once.
 */
public final class BatchValidator {
  /** The file arrived with the canonical columns. Any other was made from an original, which the manifest names. */
  public static final String CANONICAL_MAPPING = "canonical-1";
  private static final Set<String> CASH_ENTRIES = Set.of("FEE", "TAX", "INTEREST");
  private static final String CONVERSION = "CONVERSION";

  /** Events for which a broker may pay or take another currency. The others say directly which cash they change. */
  private static final Set<String> SETTLED_ELSEWHERE = Set.of("TRADE", "INCOME", "FEE", "TAX");
  private static final List<String> FX_QUOTES = List.of("USD", "GBP");

  /** What a price may count, with the currency of the instrument it belongs to. */
  private static final Map<String, QuotationUnit> PRICE_UNITS = Stream.of(
      QuotationUnit.of(Currency.USD), QuotationUnit.of(Currency.GBP), QuotationUnit.GBX)
      .collect(Collectors.toMap(QuotationUnit::code, u -> u));
  private static final String UNITS = "Only USD, GBP and GBX for pence are supported";
  private static final BigDecimal LARGEST_JUMP = new BigDecimal("50");

  /** The rules of a calculation method. Rules of a released method never change, so new ones get their own name. */
  public enum Rules { ONE, TWO, THREE }

  /** One instrument id in one row, and the date it must be effective on. */
  private record Mention(RowReader cells, String instrumentId, LocalDate on, boolean partOfBook) {}

  private record InstrumentVersion(String id, String symbol, @Nullable String currency, LocalDate from, LocalDate to) {
    boolean covers(LocalDate day) {
      return !day.isBefore(from) && !day.isAfter(to);
    }

    boolean overlaps(InstrumentVersion other) {
      return !from.isAfter(other.to) && !other.from.isAfter(to);
    }
  }

  /** A dividend notice or a booked income event, waiting to be paired with the other. */
  private record Entitlement(RowReader cells, String instrumentId) {}

  /** When a price or rate was formed and when it could be had. A time that cannot be read is null. */
  private record Observation(Instant observed, Instant available) {}

  /** A price with its row. The price is in the currency and not in pence. */
  private record Priced(RowReader cells, Money price) {}

  /** An event of an instrument. Stated means that its file says the currency. Only a trade has a price. */
  private record Settled(String type, @Nullable String currency, boolean stated, @Nullable BigDecimal price) {}

  /** One usable rate and where it comes from. */
  private record Fixing(RowReader cells, LocalDate session, String source, Observation times) {
    /** The columns in which two rates cannot be of one fixing. */
    List<String> differences(Fixing other) {
      List<String> columns = new ArrayList<>();
      if (!source.equals(other.source)) {
        columns.add("source_id");
      }
      if (!times.observed.equals(other.times.observed)) {
        columns.add("observed_at");
      }
      if (!times.available.equals(other.times.available)) {
        columns.add("available_at");
      }
      return columns;
    }
  }

  private final Rules rules;
  private final RunManifest manifest;
  private final TradingCalendar calendar;
  private final Mandate mandate;
  private final @Nullable FxPolicies fx;
  private final InputFiles files;
  private final Instant openingClose;
  private final Instant closingClose;

  /** Which day's rates each session uses, without those that have none. Empty for a method without FX policies. */
  private final Map<LocalDate, LocalDate> fixingDays = new HashMap<>();

  private final List<Problem> problems = new ArrayList<>();
  private final List<ExcludedEvent> excluded = new ArrayList<>();
  private final Map<String, Integer> rowsRead = new HashMap<>();
  private final Set<String> keys = new HashSet<>();
  private final Map<String, List<InstrumentVersion>> versionsById = new HashMap<>();
  private final Map<String, List<InstrumentVersion>> versionsBySymbol = new HashMap<>();
  private final List<Fixing> fixings = new ArrayList<>();
  private final List<Mention> mentions = new ArrayList<>();
  private final Map<LocalDate, Map<String, Priced>> prices = new HashMap<>();
  private final Map<Mention, Settled> settled = new LinkedHashMap<>();
  private boolean severalBalances;
  private final List<Entitlement> notices = new ArrayList<>();
  private final List<Entitlement> receipts = new ArrayList<>();
  private final List<Entitlement> unsupportedActions = new ArrayList<>();

  private BatchValidator(
      Rules rules, RunManifest manifest, TradingCalendar calendar, Mandate mandate, @Nullable FxPolicies fx,
      InputFiles files) {
    this.rules = rules;
    this.manifest = manifest;
    this.calendar = calendar;
    this.mandate = mandate;
    this.fx = fx;
    this.files = files;
    require(calendar.areConsecutive(manifest.openingSession(), manifest.closingSession()),
        "Opening and closing dates are not consecutive sessions of the supplied calendar");
    this.openingClose = calendar.closeOf(manifest.openingSession());
    this.closingClose = calendar.closeOf(manifest.closingSession());
    require(!manifest.knowledgeCutoff().isBefore(closingClose), "Knowledge cutoff is before the closing close");
    require(mandate.organisation().equals(manifest.organisation()) && mandate.book().equals(manifest.book()),
        "Policy belongs to another organisation or book");
    require(!mandate.effectiveFrom().isAfter(manifest.closingSession()), "Policy is not effective yet");
    require(!mandate.recordedAt().isAfter(manifest.knowledgeCutoff()),
        "Policy was recorded after the knowledge cutoff");
  }

  /** Size limits apply to files that arrive. Those accepted earlier stay readable, whatever the limits were then. */
  public static ValidationResult validate(SourceFile manifestFile, InputFiles files, boolean arriving, Rules rules) {
    return arriving
        ? validate(readArriving(manifestFile), Limits.withinSetSize(manifestFile, files), true, rules)
        : validate(RunManifest.read(manifestFile.content()), files, false, rules);
  }

  /** What a set says it is, before any of its files is read. */
  public static RunManifest manifest(SourceFile manifestFile, boolean arriving) {
    return arriving ? readArriving(manifestFile) : RunManifest.read(manifestFile.content());
  }

  public static RunManifest readArriving(SourceFile manifestFile) {
    Limits.requireSettings(manifestFile);
    RunManifest manifest = RunManifest.read(manifestFile.content());
    Limits.requireRows(manifest);
    return manifest;
  }

  /**
   * For a manifest that somebody sends. Version 2 states what Atlas itself saw, so from anyone else it would be a claim
   * about Atlas.
   */
  public static void requireFromOutside(SourceFile manifestFile) {
    Limits.requireSettings(manifestFile);
    require(!RunManifest.read(manifestFile.content()).isGenerated(), "Only Atlas writes a manifest of version "
        + RunManifest.GENERATED + ". Send version 1, or collect the files in the browser");
  }

  /** The rows of a file without its header, or null if it is not readable CSV. Stops counting above the limit. */
  public static @Nullable Integer countRows(SourceFile file) {
    try {
      return Math.max(0, records(file, Limits.MAX_ROWS + 2).size() - 1);
    } catch (InvalidInputException | CsvFormatException e) {
      return null; // The validator says what is wrong.
    }
  }

  /** One row of a stored file, counted from 1 after the header. */
  public static Optional<BatchRow> row(SourceFile file, int number) {
    try {
      List<CsvRecord> records = records(file, number + 1);
      if (number < 1 || records.size() <= number) {
        return Optional.empty();
      }
      List<String> header = records.getFirst().fields();
      CsvRecord record = records.get(number);
      Map<String, String> values = new LinkedHashMap<>();
      for (int i = 0; i < Math.min(header.size(), record.fields().size()); i++) {
        values.put(header.get(i), record.fields().get(i));
      }
      return Optional.of(new BatchRow(number, record.line(), values));
    } catch (CsvFormatException e) {
      return Optional.empty();
    }
  }

  private static List<CsvRecord> records(SourceFile file, int limit) throws CsvFormatException {
    String text = SourceFile.utf8(file.content());
    return CsvReader.read(text.startsWith("\uFEFF") ? text.substring(1) : text, limit);
  }

  private static ValidationResult validate(
      RunManifest manifest, InputFiles files, boolean arriving, Rules rules) {
    SourceFile calendar = files.open(manifest.calendarFile());
    require(calendar.sha256().equals(manifest.calendarSha256()), "Calendar does not match its checksum");
    SourceFile policy = files.open(manifest.policyFile());
    require(policy.sha256().equals(manifest.policySha256()), "Policy does not match its checksum");
    if (arriving) {
      Limits.requireSettings(calendar);
      Limits.requireSettings(policy);
    }
    // For an older method this is a field it does not know, as it always was.
    require(rules == Rules.THREE || manifest.fxPolicies() == null, "manifest has unexpected field fx_policy");
    FxPolicies fx = rules == Rules.THREE ? FxPolicies.read(manifest, files, arriving) : null;
    return new BatchValidator(rules, manifest, CalendarReader.read(calendar.content()),
        Mandate.read(policy.content(), rules), fx, files).run();
  }

  private ValidationResult run() {
    if (fx != null) {
      findFixingDays(fx);
    }
    List<BatchResult> results = new ArrayList<>();
    Set<String> supplied = new HashSet<>();
    Set<String> names = new HashSet<>();
    for (BatchManifest batch : manifest.batches()) {
      boolean first = supplied.add(key(batch.role(), batch.session()));
      if (!names.add(batch.file()) || !first) {
        report(Code.DUPLICATE_BATCH, batch.file(), "File, or role and session, is listed more than once");
        results.add(new BatchResult(batch, null));
        continue;
      }
      checkProvenance(batch);
      List<BatchRow> rows = readRows(batch);
      results.add(new BatchResult(batch, rows));
      if (rows != null) {
        rowsRead.put(key(batch.role(), batch.session()), rows.size());
        rows.forEach(row -> checkRow(batch, new RowReader(batch.file(), row, problems)));
      }
    }
    for (Role role : Role.values()) {
      if (role != Role.EXTERNAL_VALUATION || isFullProfile()) {
        requireSupplied(role, supplied);
      }
    }
    if (rules != Rules.ONE) {
      checkCopies(results);
    }
    checkCurrencyStated(results);
    checkAcrossFiles();
    return new ValidationResult(manifest, calendar, mandate, fx, results, excluded, problems);
  }

  private void findFixingDays(FxPolicies policies) {
    for (LocalDate session : List.of(manifest.openingSession(), manifest.closingSession())) {
      try {
        fixingDays.put(session, policies.of(session, manifest).fixingDay(session));
      } catch (InvalidInputException e) {
        report(Code.NO_FX_FIXING, manifest.batches().stream()
            .filter(b -> b.role() == Role.FX && b.session().equals(session)).map(BatchManifest::file).findFirst()
            .orElse(null), e.getMessage());
      }
    }
  }

  private void requireSupplied(Role role, Set<String> supplied) {
    if (role.coversOpening() && !supplied.contains(key(role, manifest.openingSession()))) {
      report(Code.MISSING_BATCH, null, "No " + role + " batch for " + manifest.openingSession());
    }
    if (role.coversClosing() && !supplied.contains(key(role, manifest.closingSession()))) {
      report(Code.MISSING_BATCH, null, "No " + role + " batch for " + manifest.closingSession());
    }
  }

  /**
   * A ledger file sent as its own control. Rows are compared with their dates, so this does not find a copy whose dates
   * were changed. That one looks exactly like the statement of a day without activity.
   */
  private void checkCopies(List<BatchResult> results) {
    for (BatchResult control : results) {
      for (BatchResult ledger : results) {
        if (control.manifest().role().isControl() && ledger.manifest().role().isLedger()
            && control.rows() != null && ledger.rows() != null && !control.rows().isEmpty()
            && content(control).equals(content(ledger))) {
          report(Code.NOT_INDEPENDENT, control.manifest().file(), "Holds the same rows as "
              + ledger.manifest().file() + ", which is part of the ledger. A copy cannot check it");
        }
      }
    }
  }

  /** The rows without their order, each with how often it occurs. */
  private static Map<Map<String, String>, Long> content(BatchResult batch) {
    return batch.rows().stream().collect(Collectors.groupingBy(BatchRow::values, Collectors.counting()));
  }

  // --- One file ---

  private void checkProvenance(BatchManifest batch) {
    String file = batch.file();
    if (!batch.organisation().equals(manifest.organisation()) || !batch.book().equals(manifest.book())) {
      report(Code.WRONG_BOOK, file, "Batch belongs to another organisation or book");
    }
    boolean opening = batch.role().coversOpening() && batch.session().equals(manifest.openingSession());
    boolean closing = batch.role().coversClosing() && batch.session().equals(manifest.closingSession());
    if (!opening && !closing) {
      report(Code.WRONG_SESSION, file, "Batch session is not one this role must cover");
    }
    if (batch.role() == Role.EXTERNAL_VALUATION && !isFullProfile()) {
      report(Code.UNEXPECTED_BATCH, file, "The positions-only profile would not compare this valuation");
    }
    if (batch.exportedBy().isAfter(batch.receivedAt())) {
      report(Code.INVALID_VALUE, file, "Batch was received before it was exported");
    }
    if (batch.receivedAt().isAfter(manifest.knowledgeCutoff())) {
      report(Code.AFTER_CUTOFF, file, "Batch was received after the knowledge cutoff");
    }
    if (rules != Rules.ONE && batch.role().statesASession() && calendar.closes().containsKey(batch.session())) {
      Instant close = calendar.closeOf(batch.session());
      if (batch.exportedBy().isBefore(close)) {
        report(Code.EXPORTED_TOO_EARLY, file, (batch.exportedAt() == null ? "Received at " : "Exported at ")
            + batch.exportedBy() + ", before the session of "
            + batch.session() + " closed at " + close + ". Export it again after the close");
      }
    }
    if (fx != null && batch.role() == Role.FX && (opening || closing)
        && !batch.producingSystem().equals(fx.of(batch.session(), manifest).producingSystem())) {
      report(Code.POLICY_MISMATCH, file, "The FX policy takes rates from another system");
    }
    if (batch.original() == null && !batch.mappingVersion().equals(CANONICAL_MAPPING)) {
      report(Code.UNSUPPORTED_MAPPING, file, "Only mapping " + CANONICAL_MAPPING + " is supported");
    }
    if (!batch.isStatedComplete() && batch.completeConfirmedBy() == null) {
      report(Code.INCOMPLETE_COVERAGE, file, "Source does not state that the file is COMPLETE");
    }
    // Necessary, not sufficient: different names do not prove that two systems are independent.
    if (batch.role().isControl() && manifest.batches().stream().anyMatch(other -> other.role().isLedger()
        && other.producingSystem().equalsIgnoreCase(batch.producingSystem()))) {
      report(Code.NOT_INDEPENDENT, file, "Control comes from the same system as the ledger");
    }
    // Two mappings can make different rows from one export, so comparing the rows would not find this.
    if (batch.role().isControl() && manifest.batches().stream().anyMatch(other -> other.role().isLedger()
        && (batch.original() != null || other.original() != null) && other.sentSha256().equals(batch.sentSha256()))) {
      report(Code.NOT_INDEPENDENT, file, "Control was made from the same export as the ledger");
    }
  }

  /** The file's rows, or null if it is not the attested, well-formed CSV. */
  private List<BatchRow> readRows(BatchManifest batch) {
    String name = batch.file();
    List<CsvRecord> records;
    try {
      SourceFile file = files.open(name);
      if (!file.sha256().equals(batch.sha256())) {
        report(Code.CHECKSUM_MISMATCH, name, "File content is not what the manifest attests");
        return null;
      }
      Integer expected = batch.expectedRows();
      // The header, the expected rows and one that should not be there.
      records = records(file, (expected == null ? Limits.MAX_ROWS : expected) + 2);
    } catch (InvalidInputException e) {
      report(Code.UNREADABLE_FILE, name, e.getMessage());
      return null;
    } catch (CsvFormatException e) {
      problems.add(new Problem(Code.INVALID_CSV, name, null, e.line(), null, e.getMessage()));
      return null;
    }

    List<String> columns = batch.role().columns();
    List<String> header = records.isEmpty() ? List.of() : records.getFirst().fields();
    List<String> form = batch.role().form(header);
    if (form == null || rules != Rules.THREE && !form.equals(columns)) {
      report(Code.INVALID_HEADER, name, "Header must hold each of these columns once: " + String.join(",", columns));
      return null;
    }

    if (batch.rowsObserved() != null && batch.rowsObserved() != records.size() - 1) {
      report(Code.ROW_COUNT_MISMATCH, name, "The manifest says that Atlas read " + batch.rowsObserved()
          + " rows, which this file does not have");
      return null;
    }
    if (batch.rowsObserved() == null && batch.rowCount() != null && records.size() - 1 > batch.rowCount()) {
      report(Code.ROW_COUNT_MISMATCH, name, "Manifest declares " + batch.rowCount() + " rows, file has more");
      return null;
    }
    List<BatchRow> rows = new ArrayList<>();
    for (CsvRecord record : records.subList(1, records.size())) {
      Map<String, String> values = new LinkedHashMap<>();
      if (record.fields().size() == header.size()) {
        form.forEach(c -> values.put(c, record.fields().get(header.indexOf(c))));
      }
      rows.add(new BatchRow(rows.size() + 1, record.line(), values));
    }
    // The source counts the rows it sent. One of them can become two here.
    int sent = batch.original() == null ? rows.size() : batch.original().rowCount();
    if (batch.rowCount() != null && sent != batch.rowCount()) {
      report(Code.ROW_COUNT_MISMATCH, name,
          "Manifest declares " + batch.rowCount() + " rows, file has " + sent);
    }
    return rows;
  }

  // --- One row ---

  private void checkRow(BatchManifest batch, RowReader cells) {
    if (cells.row().values().isEmpty()) {
      cells.report(Code.WRONG_FIELD_COUNT, null, "Row must have " + batch.role().columns().size() + " fields");
      return;
    }
    switch (batch.role()) {
      case INSTRUMENTS -> checkInstrument(cells);
      case OPENING_POSITIONS, CONTROL_POSITIONS -> checkPosition(batch, cells);
      case OPENING_CASH, CONTROL_CASH -> checkCash(batch, cells);
      case ACTIVITY -> checkEvent(batch, cells);
      case PRICES -> checkPrice(batch, cells);
      case FX -> checkFx(batch, cells);
      case ACTIONS -> checkAction(batch, cells);
      case EXTERNAL_VALUATION -> checkValuation(batch, cells);
    }
  }

  private void checkInstrument(RowReader cells) {
    String id = cells.text("instrument_id");
    String symbol = cells.text("symbol");
    cells.text("venue");
    String currency = checkPriceUnit(cells);
    LocalDate from = cells.date("valid_from");
    LocalDate to = cells.isEmpty("valid_to") ? LocalDate.MAX : cells.date("valid_to");
    if (id == null || symbol == null || from == null || to == null) {
      return;
    }
    if (to.isBefore(from)) {
      cells.report(Code.INVALID_VALUE, "valid_to", "valid_to is before valid_from");
      return;
    }
    InstrumentVersion version = new InstrumentVersion(id, symbol, currency, from, to);
    List<InstrumentVersion> sameId = versionsById.computeIfAbsent(id, k -> new ArrayList<>());
    List<InstrumentVersion> sameSymbol = versionsBySymbol.computeIfAbsent(symbol.toUpperCase(Locale.ROOT), k -> new ArrayList<>());
    if (sameId.stream().anyMatch(version::overlaps)) {
      cells.report(Code.AMBIGUOUS_INSTRUMENT, "instrument_id", "Two versions of this instrument overlap");
    } else if (sameSymbol.stream().anyMatch(o -> !o.id().equals(id) && version.overlaps(o))) {
      // Possibly one security split in two, which would understate its weight.
      cells.report(Code.AMBIGUOUS_INSTRUMENT, "symbol", "Symbol belongs to another instrument on the same dates");
    }
    sameId.add(version);
    sameSymbol.add(version);
  }

  /** Dollars per share for methods 1 and 2. A price in cents or pence would be 100 times too large. */
  private @Nullable String checkPriceUnit(RowReader cells) {
    if (rules != Rules.THREE) {
      cells.expect("currency", "USD");
      cells.expect("price_unit", "USD");
      return "USD";
    }
    String currency = cells.row().values().get("currency");
    if (!FX_QUOTES.contains(currency)) {
      cells.report(Code.UNSUPPORTED_VALUE, "currency", "Only USD and GBP are supported. Pence is a price unit");
      return null;
    }
    QuotationUnit unit = PRICE_UNITS.get(cells.row().values().get("price_unit"));
    if (unit == null) {
      cells.report(Code.UNSUPPORTED_VALUE, "price_unit", UNITS);
    } else if (!unit.currency().code().equals(currency)) {
      cells.report(Code.INVALID_VALUE, "price_unit", "A price in " + unit.code() + " does not fit an instrument in " + currency);
    }
    return currency;
  }

  private void checkPosition(BatchManifest batch, RowReader cells) {
    checkSession(batch, cells, "as_of");
    cells.nonnegative("units");
    String id = cells.text("instrument_id");
    if (id != null) {
      checkUnique(batch, cells, "instrument_id", id);
      mentions.add(new Mention(cells, id, batch.session(), true));
    }
  }

  private void checkCash(BatchManifest batch, RowReader cells) {
    checkSession(batch, cells, "as_of");
    String currency = rules == Rules.THREE ? checkMoney(cells, "currency")
        : cells.expect("currency", "USD") ? "USD" : null;
    if (currency != null) {
      checkUnique(batch, cells, "currency", currency);
      if (!currency.equals("USD")) {
        severalBalances = true;
      }
    }
    BigDecimal overdraft = currency == null ? null : mandate.overdrafts().get(new Currency(currency));
    if (batch.role() == Role.OPENING_CASH && overdraft == null) {
      cells.nonnegative("amount");
    } else {
      BigDecimal amount = cells.decimal("amount");
      if (batch.role() == Role.OPENING_CASH && amount != null && amount.negate().compareTo(overdraft) > 0) {
        cells.report(Code.INVALID_VALUE, "amount", "Below the overdraft of " + overdraft.toPlainString()
            + " that the policy allows in " + currency);
      }
    }
    switch (cells.row().values().get("basis")) {
      case "TRADE_DATE" -> { }
      case "SETTLED" -> cells.report(Code.BASIS_MISMATCH, "basis", "Expected trade-date cash. Received settled cash.");
      default -> cells.report(Code.UNSUPPORTED_VALUE, "basis", "Only TRADE_DATE is supported");
    }
  }

  /** A currency in which there can be cash, or null if the cell holds none. */
  private @Nullable String checkMoney(RowReader cells, String column) {
    String currency = cells.row().values().get(column);
    if (FX_QUOTES.contains(currency)) {
      return currency;
    }
    cells.report(Code.UNSUPPORTED_VALUE, column, "Only USD and GBP are supported. Pence is a price unit");
    return null;
  }

  private void checkEvent(BatchManifest batch, RowReader cells) {
    boolean stated = cells.row().values().containsKey("currency");
    String currency = stated ? checkMoney(cells, "currency") : "USD";
    BigDecimal toCash = null;
    String eventId = cells.text("event_id");
    if (eventId != null) {
      checkUnique(batch, cells, "event_id", eventId);
    }
    String sequence = cells.row().values().get("sequence");
    if (!sequence.matches("[0-9]{1,18}")) {
      cells.report(Code.INVALID_VALUE, "sequence", "sequence must be a whole number");
      sequence = null;
    }

    boolean income = false;
    BigDecimal price = null;
    boolean hasInstrument = false;
    String type = cells.row().values().get("type");
    switch (type) {
      case "FLOW" -> {
        cells.decimal("amount");
        cells.expectEmpty("instrument_id", "units", "price", "fee");
        if (stated) {
          cells.expectEmpty("other_currency", "other_amount");
        }
      }
      case "TRADE" -> {
        hasInstrument = true;
        BigDecimal units = cells.decimal("units");
        if (units != null && units.signum() == 0) {
          cells.report(Code.INVALID_VALUE, "units", "units must not be zero");
        }
        price = cells.positive("price");
        BigDecimal fee = cells.nonnegative("fee");
        cells.expectEmpty("amount");
        if (units != null && price != null && fee != null) {
          toCash = units.multiply(price).add(fee).negate();
        }
      }
      case "INCOME" -> {
        hasInstrument = true;
        income = true;
        toCash = cells.positive("amount");
        cells.expectEmpty("units", "price", "fee");
      }
      case String t when rules != Rules.ONE && CASH_ENTRIES.contains(t) -> {
        BigDecimal amount = cells.decimal("amount");
        if (amount != null && amount.signum() == 0) {
          cells.report(Code.INVALID_VALUE, "amount", "amount must not be zero");
        }
        cells.expectEmpty("units", "price", "fee");
        toCash = amount;
        if (type.equals("INTEREST")) {
          cells.expectEmpty("instrument_id");
          if (stated) {
            cells.expectEmpty("other_currency", "other_amount");
          }
        } else {
          hasInstrument = !cells.row().values().get("instrument_id").isEmpty();
        }
      }
      case String t when stated && t.equals(CONVERSION) -> {
        toCash = cells.decimal("amount");
        if (!cells.isEmpty("fee")) {
          cells.nonnegative("fee");
        }
        cells.expectEmpty("instrument_id", "units", "price");
      }
      default -> cells.report(Code.UNSUPPORTED_VALUE, "type", rules == Rules.ONE
          ? "Only FLOW, TRADE and INCOME are supported"
          : rules == Rules.THREE && type.equals(CONVERSION)
          ? "A conversion needs the columns " + String.join(", ", batch.role().extraColumns())
          : "Only FLOW, TRADE, INCOME, FEE, TAX" + (rules == Rules.THREE ? ", INTEREST and CONVERSION" : " and INTEREST")
              + " are supported");
    }
    if (stated && (type.equals(CONVERSION) || SETTLED_ELSEWHERE.contains(type))) {
      checkOtherSide(cells, type, currency, toCash);
    }

    Instant at = cells.instant("occurred_at");
    if (at == null) {
      return;
    }
    if (at.isAfter(batch.exportedBy())) {
      cells.report(Code.FUTURE_EVENT, "occurred_at", batch.exportedAt() == null
          ? "Event is later than the arrival of the file that contains it"
          : "Event is later than the export that contains it");
      return;
    }
    // Replay order decides whether cash covers each event, so a tie cannot be broken by guesswork.
    if (sequence != null && !keys.add("order|" + at + "|" + Long.parseLong(sequence))) {
      cells.report(Code.AMBIGUOUS_ORDER, "sequence", "Another event has the same time and sequence");
    }
    boolean inWindow = at.isAfter(openingClose) && !at.isAfter(closingClose);
    if (!inWindow) {
      excluded.add(new ExcludedEvent(cells.file(), cells.row(),
          at.isAfter(closingClose) ? Reason.AFTER_CLOSING_CLOSE : Reason.AT_OR_BEFORE_OPENING_CLOSE));
    }
    String id = hasInstrument ? cells.text("instrument_id") : null;
    if (id != null) {
      Mention mention = new Mention(cells, id, LocalDate.ofInstant(at, calendar.zone()), inWindow);
      mentions.add(mention);
      if (inWindow) {
        settled.put(mention, new Settled(type, currency, stated, price));
      }
      if (income && inWindow) {
        receipts.add(new Entitlement(cells, id));
      }
    }
  }

  /**
   * What the event did to cash in another currency. Both amounts are needed, because a rate that Atlas chose would hide
   * what the conversion cost. They have opposite signs in a conversion. In any other event the second replaces the first.
   */
  private void checkOtherSide(RowReader cells, String type, @Nullable String currency, @Nullable BigDecimal toCash) {
    boolean conversion = type.equals(CONVERSION);
    if (!conversion && cells.isEmpty("other_currency") && cells.isEmpty("other_amount")) {
      return;
    }
    if (cells.isEmpty("other_amount") || cells.isEmpty("other_currency")) {
      cells.report(Code.INVALID_VALUE, cells.isEmpty("other_amount") ? "other_amount" : "other_currency",
          "A payment in another currency needs its currency and both amounts. Atlas does not work one out from a rate");
      return;
    }
    String other = checkMoney(cells, "other_currency");
    if (other != null && other.equals(currency)) {
      cells.report(Code.INVALID_VALUE, "other_currency", "Must differ from currency");
    }
    BigDecimal amount = cells.decimal("other_amount");
    if (amount != null && toCash != null
        && (toCash.signum() == 0 || amount.signum() != (conversion ? -toCash.signum() : toCash.signum()))) {
      cells.report(Code.INVALID_VALUE, "other_amount", conversion
          ? "amount and other_amount must not be zero, and one is paid and the other received"
          : "Must have the sign of what this event does to cash: negative if it is paid, positive if it is received");
    }
  }

  private void checkPrice(BatchManifest batch, RowReader cells) {
    checkSession(batch, cells, "session_date");
    QuotationUnit unit = PRICE_UNITS.get(cells.row().values().get("currency"));
    if (rules != Rules.THREE) {
      cells.expect("currency", "USD");
    } else if (unit == null) {
      cells.report(Code.UNSUPPORTED_VALUE, "currency", UNITS);
    }
    BigDecimal price = cells.positive("raw_close");
    cells.text("source_id");
    Instant observed = checkObservation(batch, cells, calendar.zone(), batch.session()).observed();
    if (observed != null && calendar.closes().containsKey(batch.session())
        && observed.isBefore(calendar.closeOf(batch.session()))
        && LocalDate.ofInstant(observed, calendar.zone()).equals(batch.session())) {
      cells.report(Code.STALE_OBSERVATION, "observed_at", "A closing price cannot be observed before the close");
    }
    String id = cells.text("instrument_id");
    if (id != null) {
      boolean first = checkUnique(batch, cells, "instrument_id", id);
      mentions.add(new Mention(cells, id, batch.session(), false));
      if (first && unit != null && price != null) {
        prices.computeIfAbsent(batch.session(), k -> new HashMap<>())
            .put(id, new Priced(cells, new Quote(price, unit).toPrice()));
      }
    }
  }

  private void checkFx(BatchManifest batch, RowReader cells) {
    checkSession(batch, cells, "session_date");
    cells.positive("rate");
    String source = cells.text("source_id");
    ZoneId zone = fx == null ? calendar.fxFixingZone() : fx.of(batch.session(), manifest).fixingZone();
    LocalDate day = fx == null ? batch.session() : fixingDays.get(batch.session());
    Observation times = checkObservation(batch, cells, zone, day);
    boolean euroBase = cells.expect("base_ccy", "EUR");
    String quote = cells.row().values().get("quote_ccy");
    if (!FX_QUOTES.contains(quote)) {
      cells.report(Code.UNSUPPORTED_VALUE, "quote_ccy", "Only USD and GBP are supported");
    } else if (euroBase && checkUnique(batch, cells, "quote_ccy", quote) && source != null
        && times.available() != null && times.observed() != null
        && LocalDate.ofInstant(times.observed(), zone).equals(day)) {
      fixings.add(new Fixing(cells, batch.session(), source, times));
    }
  }

  private void checkAction(BatchManifest batch, RowReader cells) {
    checkSession(batch, cells, "session_date");
    cells.text("source_id");
    String id = cells.text("instrument_id");
    String type = cells.text("action_type");
    if (id == null || type == null) {
      return;
    }
    checkUnique(batch, cells, "action_type", id + "|" + type);
    mentions.add(new Mention(cells, id, batch.session(), false));
    (type.equals("CASH_DIVIDEND") ? notices : unsupportedActions).add(new Entitlement(cells, id));
  }

  private void checkValuation(BatchManifest batch, RowReader cells) {
    checkSession(batch, cells, "session_date");
    checkUnique(batch, cells, "session_date", "");
    cells.positive("book_value_gbp");
    cells.decimal("net_flow_gbp");
    cells.decimal("pnl_gbp");
    cells.text("source_id");
    String policyId = cells.text("policy_id");
    if (policyId != null && isFullProfile() && !policyId.equals(mandate.valuationPolicyId())) {
      cells.report(Code.POLICY_MISMATCH, "policy_id", "Prepared under a different valuation policy");
    }
  }

  private void checkSession(BatchManifest batch, RowReader cells, String column) {
    LocalDate day = cells.date(column);
    if (day != null && !day.equals(batch.session())) {
      cells.report(Code.WRONG_SESSION, column, "Row is for a different date than its batch");
    }
  }

  private boolean checkUnique(BatchManifest batch, RowReader cells, String column, String value) {
    boolean unique = keys.add(key(batch.role(), batch.session()) + "|" + value);
    if (!unique) {
      cells.report(Code.DUPLICATE, column, "Repeats an earlier row");
    }
    return unique;
  }

  /**
   * The observation must be of the expected day and have been available by the cutoff. That is the session or, for rates
   * on a day without a fixing, an earlier one. It is null if there is none, which has been reported.
   */
  private Observation checkObservation(BatchManifest batch, RowReader cells, ZoneId zone, @Nullable LocalDate expected) {
    Instant observed = cells.instant("observed_at");
    Instant available = cells.instant("available_at");
    if (available != null && available.isAfter(manifest.knowledgeCutoff())) {
      cells.report(Code.AFTER_CUTOFF, "available_at", "Not yet available at the knowledge cutoff");
    } else if (rules != Rules.ONE && available != null && available.isAfter(batch.exportedBy())) {
      cells.report(Code.EXPORTED_TOO_EARLY, "available_at", "Available at " + available
          + ", after the file was " + (batch.exportedAt() == null ? "received" : "exported") + " at "
          + batch.exportedBy());
    }
    if (observed == null) {
      return new Observation(null, available);
    }
    if (available != null && available.isBefore(observed)) {
      cells.report(Code.INVALID_VALUE, "available_at", "Available before it was observed");
    }
    LocalDate day = LocalDate.ofInstant(observed, zone);
    boolean carried = expected != null && !expected.equals(batch.session());
    if (expected != null && day.isBefore(expected)) {
      cells.report(Code.STALE_OBSERVATION, "observed_at", carried
          ? "Observed before " + expected + ", the last day with a fixing"
          : "Observed on an earlier date than its session");
    } else if (expected != null && day.isAfter(expected)) {
      cells.report(Code.FUTURE_OBSERVATION, "observed_at", carried
          ? "Nothing was fixed on that day. The session uses the rates of " + expected
          : "Observed on a later date than its session");
    }
    return new Observation(observed, available);
  }

  // --- Across files. Each check needs all its files, whose absence is already reported. ---

  private void checkAcrossFiles() {
    LocalDate opening = manifest.openingSession();
    LocalDate closing = manifest.closingSession();
    String noCash = "No cash balance is stated. A zero balance needs a row";
    checkNotEmpty(Role.OPENING_CASH, opening, Code.MISSING_CASH, noCash);
    checkNotEmpty(Role.CONTROL_CASH, closing, Code.MISSING_CASH, noCash);
    checkNotEmpty(Role.EXTERNAL_VALUATION, closing, Code.MISSING_VALUATION, "No external valuation is stated");
    checkFxPresent(opening);
    checkFxPresent(closing);
    if (rules != Rules.ONE) {
      checkOneFixing();
    }
    if (!wasRead(Role.INSTRUMENTS, closing)) {
      return;
    }
    Set<String> inBook = resolveMentions();
    for (String id : inBook) {
      checkPricePresent(id, opening);
      checkPricePresent(id, closing);
    }
    if (rules == Rules.THREE) {
      inBook.forEach(this::checkCurrency);
      checkSettlement();
    }
    for (Entitlement action : unsupportedActions) {
      if (inBook.contains(action.instrumentId())) {
        action.cells().report(Code.UNSUPPORTED_ACTION, "action_type",
            "This corporate action is not modelled, so the book cannot be valued");
      }
    }
    if (wasRead(Role.ACTIVITY, closing) && wasRead(Role.ACTIONS, closing)) {
      pairDividends(inBook);
    }
  }

  /**
   * The dollar and sterling rate together give one cross rate, so they must be of one fixing. Between sessions only
   * the time of day is compared, in the zone of the fixing, because a source_id may name a single export.
   */
  private void checkOneFixing() {
    List<Fixing> opening = fixingsOf(manifest.openingSession());
    List<Fixing> closing = fixingsOf(manifest.closingSession());
    boolean comparable = !opening.isEmpty() && !closing.isEmpty();
    for (List<Fixing> pair : List.of(opening, closing)) {
      if (pair.size() == 2) {
        List<String> differences = pair.get(1).differences(pair.get(0));
        if (!differences.isEmpty()) {
          pair.get(1).cells().report(Code.FX_FIXING_MISMATCH, differences.getFirst(), "Row "
              + pair.get(0).cells().row().number() + " and row " + pair.get(1).cells().row().number() + " differ in "
              + String.join(", ", differences) + ". Both rates of a session must come from one fixing");
        }
        comparable &= !differences.contains("observed_at");
      }
    }
    if (fx != null) {
      List.of(opening, closing).forEach(pair -> checkFixingTime(fx, pair));
    } else if (comparable) {
      ZoneId zone = calendar.fxFixingZone();
      LocalTime before = LocalTime.ofInstant(opening.getFirst().times().observed(), zone);
      LocalTime now = LocalTime.ofInstant(closing.getFirst().times().observed(), zone);
      if (!now.equals(before)) {
        closing.getFirst().cells().report(Code.FX_FIXING_MISMATCH, "observed_at", "Fixed at " + now + " in " + zone
            + ", but the opening rates at " + before + ". Both sessions must use the same fixing time");
      }
    }
  }

  /** Once for both rates, and not for a pair that differs, because that one is already reported. */
  private void checkFixingTime(FxPolicies policies, List<Fixing> pair) {
    if (pair.isEmpty() || pair.size() == 2 && !pair.get(0).times().observed().equals(pair.get(1).times().observed())) {
      return;
    }
    Fixing rate = pair.getFirst();
    FxPolicy policy = policies.of(rate.session(), manifest);
    if (!policy.isInWindow(rate.times().observed(), fixingDays.get(rate.session()))) {
      rate.cells().report(Code.FX_FIXING_MISMATCH, "observed_at", "Fixed at "
          + LocalTime.ofInstant(rate.times().observed(), policy.fixingZone()) + " in " + policy.fixingZone()
          + ". The FX policy takes the rates of " + policy.fixingTime() + ", give or take "
          + policy.window().toMinutes() + " minutes");
    }
  }

  private List<Fixing> fixingsOf(LocalDate session) {
    return fixings.stream().filter(f -> f.session().equals(session)).toList();
  }

  /**
   * An instrument has one currency from one close to the next, and its prices are in it. A price 50 times the one before
   * is more likely in the wrong unit than true. An announced action explains it and is refused by itself.
   */
  private void checkCurrency(String id) {
    Priced before = prices.getOrDefault(manifest.openingSession(), Map.of()).get(id);
    Priced now = prices.getOrDefault(manifest.closingSession(), Map.of()).get(id);
    String opening = currencyOn(id, manifest.openingSession());
    String closing = currencyOn(id, manifest.closingSession());
    boolean fits = true;
    if (opening != null && closing != null && !opening.equals(closing)) {
      report(Code.AMBIGUOUS_INSTRUMENT, fileOf(Role.INSTRUMENTS, manifest.closingSession()), "Instrument " + id
          + " changes from " + opening + " to " + closing + " between the two closes, which is not modelled");
      return;
    }
    for (Priced p : Stream.of(before, now).filter(Objects::nonNull).toList()) {
      String currency = p == before ? opening : closing;
      if (currency != null && !p.price().currency().code().equals(currency)) {
        p.cells().report(Code.INVALID_VALUE, "currency", "This price is in " + p.price().currency()
            + ", and the instrument in " + currency);
        fits = false;
      }
    }
    if (fits && before != null && now != null && before.price().currency().equals(now.price().currency())
        && isWithoutAction(id)) {
      if (isJump(now.price().amount(), before.price().amount())) {
        now.cells().report(Code.PRICE_JUMP, "raw_close", "More than 50 times above or below the previous close. "
            + "Check whether the price is in pounds or pence");
      }
    }
  }

  private @Nullable String currencyOn(String id, LocalDate day) {
    return versionsById.getOrDefault(id, List.of()).stream().filter(v -> v.covers(day)).map(InstrumentVersion::currency)
        .filter(Objects::nonNull).findFirst().orElse(null);
  }

  /**
   * An event is in the currency of its instrument, and a payment in another one is stated beside it. A trade at more than
   * 50 times the prices of both closes, or less than a 50th, is more likely in the wrong unit than true.
   */
  private void checkSettlement() {
    settled.forEach((mention, event) -> {
      String currency = currencyOn(mention.instrumentId(), mention.on());
      if (currency == null || event.currency() == null) {
        return;
      }
      if (!currency.equals(event.currency())) {
        mention.cells().report(Code.INVALID_VALUE, event.stated() ? "currency" : "instrument_id", event.type()
            + " in " + event.currency() + " of an instrument in " + currency + (event.stated()
            ? ". State the amount in the currency of the instrument and what was paid in other_currency and other_amount"
            : ". Activity without a column currency is in USD"));
        return;
      }
      // If it is near either close, the other close is the one that is wrong, and that is reported there.
      List<Priced> closes = prices.values().stream().map(p -> p.get(mention.instrumentId())).filter(Objects::nonNull).toList();
      if (event.price() != null && !closes.isEmpty() && isWithoutAction(mention.instrumentId())
          && closes.stream().allMatch(p -> isJump(p.price().amount(), event.price()))) {
        mention.cells().report(Code.PRICE_JUMP, "price", "More than 50 times above or below the prices at both closes. "
            + "Check whether the price is in pounds or pence");
      }
    });
  }

  private static boolean isJump(BigDecimal one, BigDecimal other) {
    return one.compareTo(other.multiply(LARGEST_JUMP)) > 0 || other.compareTo(one.multiply(LARGEST_JUMP)) > 0;
  }

  private boolean isWithoutAction(String id) {
    return unsupportedActions.stream().noneMatch(a -> a.instrumentId().equals(id));
  }

  /** With several balances a row without a currency could belong to any of them. */
  private void checkCurrencyStated(List<BatchResult> results) {
    for (BatchResult batch : results) {
      if (severalBalances && batch.manifest().role() == Role.ACTIVITY && batch.rows() != null && !batch.rows().isEmpty()
          && batch.rows().stream().noneMatch(r -> r.values().containsKey("currency"))) {
        report(Code.INVALID_HEADER, batch.manifest().file(), "The book has cash in other currencies than USD, so activity "
            + "needs the columns " + String.join(", ", Role.ACTIVITY.extraColumns()));
      }
    }
  }

  /** Reports ids that no effective instrument matches, and returns the known ones the book involves. */
  private Set<String> resolveMentions() {
    Set<String> inBook = new LinkedHashSet<>();
    for (Mention m : mentions) {
      List<InstrumentVersion> versions = versionsById.getOrDefault(m.instrumentId(), List.of());
      if (versions.stream().noneMatch(v -> v.covers(m.on()))) {
        m.cells().report(Code.UNKNOWN_INSTRUMENT, "instrument_id", "No instrument is effective under this id");
      } else if (m.partOfBook()) {
        inBook.add(m.instrumentId());
      }
    }
    return inBook;
  }

  /**
   * One notice needs one receipt. A notice alone is an entitlement Atlas does not model. Income alone may be
   * a duplicate or a misclassified deposit, which would turn a contribution into profit.
   */
  private void pairDividends(Set<String> inBook) {
    Map<String, List<Entitlement>> unpaired = new HashMap<>();
    for (Entitlement notice : notices) {
      if (inBook.contains(notice.instrumentId())) {
        unpaired.computeIfAbsent(notice.instrumentId(), k -> new ArrayList<>()).add(notice);
      }
    }
    for (Entitlement receipt : receipts) {
      List<Entitlement> waiting = unpaired.getOrDefault(receipt.instrumentId(), List.of());
      if (waiting.isEmpty()) {
        receipt.cells().report(Code.UNMATCHED_INCOME, "instrument_id", "No dividend notice supports this income");
      } else {
        waiting.removeFirst();
      }
    }
    for (Entitlement notice : notices) {
      if (unpaired.getOrDefault(notice.instrumentId(), List.of()).contains(notice)) {
        notice.cells().report(Code.UNMATCHED_DIVIDEND, "instrument_id", "No income was booked for this dividend");
      }
    }
  }

  private void checkNotEmpty(Role role, LocalDate session, Code code, String message) {
    if (Integer.valueOf(0).equals(rowsRead.get(key(role, session)))) {
      report(code, fileOf(role, session), message);
    }
  }

  private void checkFxPresent(LocalDate session) {
    for (String quote : FX_QUOTES) {
      if (wasRead(Role.FX, session) && !keys.contains(key(Role.FX, session) + "|" + quote)) {
        report(Code.MISSING_FX, fileOf(Role.FX, session), "No EUR/" + quote + " rate for " + session);
      }
    }
  }

  private void checkPricePresent(String id, LocalDate session) {
    if (wasRead(Role.PRICES, session) && !keys.contains(key(Role.PRICES, session) + "|" + id)) {
      report(Code.MISSING_PRICE, fileOf(Role.PRICES, session), "No " + session + " price for instrument " + id);
    }
  }

  private boolean isFullProfile() {
    return mandate.profile() == Mandate.Profile.FULL;
  }

  private boolean wasRead(Role role, LocalDate session) {
    return rowsRead.containsKey(key(role, session));
  }

  private String fileOf(Role role, LocalDate session) {
    return manifest.batches().stream()
        .filter(b -> b.role() == role && b.session().equals(session))
        .findFirst().orElseThrow().file();
  }

  private void report(Code code, String file, String message) {
    problems.add(new Problem(code, file, null, null, null, message));
  }

  private static String key(Role role, LocalDate session) {
    return role + "|" + session;
  }
}
