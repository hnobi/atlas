package atlas.application;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import atlas.adapters.Database;
import atlas.adapters.SourceStore;
import atlas.adapters.SourceStore.Latest;
import atlas.adapters.SourceStore.Version;
import atlas.domain.InvalidInputException;
import atlas.ingestion.Independence;
import atlas.ingestion.Limits;
import atlas.ingestion.SourceDeclaration;
import atlas.ingestion.SourceFile;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Registers where records come from. One person declares and another confirms. On the command line both are names that
 * somebody typed, so this records who is said to have done it and proves nothing.
 */
public final class SourceService {
  private static final int MOST_MONTHS = 12;

  private final Database database;

  public SourceService(Database database) {
    this.database = database;
  }

  /** The same file again changes nothing. A new version is unconfirmed until somebody confirms it. */
  public void register(String organisation, Path path, String person) {
    SourceFile file = SourceFile.read(path);
    Limits.requireSettings(file);
    SourceDeclaration declaration = SourceDeclaration.read(file.content());
    String by = requireText(person, "Person");
    database.inTransaction(c -> {
      UUID id = organisation(c, organisation);
      Optional<Version> existing = SourceStore.version(c, id, declaration.name(), declaration.version());
      if (existing.isPresent()) {
        require(existing.get().sha256().equals(file.sha256()),
            "This version is registered with different content. Give the change a new version");
      } else {
        SourceStore.insert(c, id, declaration, file, by);
      }
      return null;
    });
  }

  /** Evidence says where the proof is kept, such as the name of a contract. */
  public void confirm(String organisation, String source, String version, String evidence, LocalDate until,
      String person) {
    requireText(evidence, "Evidence");
    requireText(person, "Person");
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    require(!until.isBefore(today) && !until.isAfter(today.plusMonths(MOST_MONTHS)),
        "A confirmation ends today at the earliest and in " + MOST_MONTHS + " months at the latest");
    database.inTransaction(c -> {
      UUID id = organisation(c, organisation);
      Version declared = SourceStore.version(c, id, source, version)
          .orElseThrow(() -> new InvalidInputException("This version of the source is not registered"));
      require(!Independence.key(declared.declaredBy()).equals(Independence.key(person)),
          "Somebody else has to confirm what this person declared");
      SourceStore.confirm(c, id, declared, person, evidence, until);
      return null;
    });
  }

  public List<Latest> list(String organisation) {
    return database.inTransaction(c -> SourceStore.latest(c, organisation(c, organisation)));
  }

  private static UUID organisation(Connection c, String name) throws SQLException {
    return SourceStore.organisation(c, name)
        .orElseThrow(() -> new InvalidInputException("This organisation is not registered"));
  }
}
