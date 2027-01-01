package atlas.ingestion;

import atlas.domain.InvalidInputException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** One file that a session needs: what it is, and the session it describes. */
public record Slot(Role role, LocalDate session) {
  /** What a file turned out to be. The date is that of its first row, if it has one. */
  public record Found(List<Slot> slots, boolean knownColumns, LocalDate date) {}

  /** Without the external valuation if the policy does not compare one. */
  public static List<Slot> of(LocalDate opening, LocalDate closing, boolean valuation) {
    List<Slot> slots = new ArrayList<>();
    for (Role role : Role.values()) {
      if (role == Role.EXTERNAL_VALUATION && !valuation) {
        continue;
      }
      if (role.coversOpening()) {
        slots.add(new Slot(role, opening));
      }
      if (role.coversClosing()) {
        slots.add(new Slot(role, closing));
      }
    }
    return slots;
  }

  /** What Atlas calls the file in the import, whatever its sender called it. */
  public String fileName() {
    return role.name().toLowerCase(Locale.ROOT).replace('_', '-') + "-" + session + ".csv";
  }

  /**
   * Which of these a file can be, going by its columns and the date in its first row. An opening book and its control
   * have the same columns and differ only in that date. Whether the file is right is for the validator to say.
   */
  public static Found find(SourceFile file, List<Slot> slots) {
    List<CsvRecord> records;
    try {
      String text = SourceFile.utf8(file.content());
      records = CsvReader.read(text.startsWith("\uFEFF") ? text.substring(1) : text, 2);
    } catch (InvalidInputException | CsvFormatException e) {
      return new Found(List.of(), false, null);
    }
    List<String> header = records.isEmpty() ? List.of() : records.getFirst().fields();
    Set<Role> roles = EnumSet.noneOf(Role.class);
    for (Role role : Role.values()) {
      if (header.size() == role.columns().size() && Set.copyOf(header).equals(Set.copyOf(role.columns()))) {
        roles.add(role);
      }
    }
    LocalDate date = date(header, records);
    return new Found(slots.stream().filter(s -> roles.contains(s.role()))
        .filter(s -> date == null || date.equals(s.session())).toList(), !roles.isEmpty(), date);
  }

  private static LocalDate date(List<String> header, List<CsvRecord> records) {
    int column = Math.max(header.indexOf("as_of"), header.indexOf("session_date"));
    if (column < 0 || records.size() < 2 || records.get(1).fields().size() <= column) {
      return null;
    }
    try {
      return Formats.date(records.get(1).fields().get(column), "date");
    } catch (InvalidInputException e) {
      return null; // The validator names the row.
    }
  }
}
