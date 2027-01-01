package atlas.application;

import static atlas.domain.InvalidInputException.require;
import static atlas.domain.InvalidInputException.requireText;

import atlas.adapters.Database;
import atlas.adapters.MappingStore;
import atlas.adapters.MappingStore.Entry;
import atlas.adapters.SourceStore;
import atlas.domain.InvalidInputException;
import atlas.ingestion.Independence;
import atlas.ingestion.Limits;
import atlas.ingestion.SourceFile;
import atlas.integration.Mapping;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * Registers how to read the exports of a source. One person writes a mapping and another activates it. As with sources,
 * both are names that somebody typed on the command line.
 */
public final class MappingService {
  private final Database database;

  public MappingService(Database database) {
    this.database = database;
  }

  /** Reads a mapping file without storing it. */
  public static Mapping read(Path path) {
    return read(SourceFile.read(path));
  }

  private static Mapping read(SourceFile file) {
    Limits.requireSettings(file);
    return Mapping.read(file);
  }

  /** The same file again changes nothing. A new version is not used until somebody activates it. */
  public void register(String organisation, Path path, String person) {
    SourceFile file = SourceFile.read(path);
    Mapping mapping = read(file);
    String by = requireText(person, "Person");
    database.inTransaction(c -> {
      UUID id = SourceService.organisation(c, organisation);
      SourceStore.Latest source = SourceStore.latest(c, id).stream()
          .filter(s -> s.declaration().name().equalsIgnoreCase(mapping.source())).findFirst()
          .orElseThrow(() -> new InvalidInputException("The source of this mapping is not registered"));
      require(source.declaration().roles().contains(mapping.role()),
          "This source is not registered for the role of this mapping");
      List<Entry> same = MappingStore.all(c, id).stream()
          .filter(e -> e.mapping().name().equals(mapping.name())).toList();
      // Otherwise activating one would end the other.
      require(same.stream().allMatch(e -> e.mapping().role() == mapping.role()
          && e.mapping().source().equalsIgnoreCase(mapping.source())), "This name belongs to a mapping of another source or role");
      for (Entry e : same) {
        if (e.mapping().version().equals(mapping.version())) {
          require(e.sha256().equals(file.sha256()),
              "This version is registered with different content. Give the change a new version");
          return null;
        }
      }
      MappingStore.insert(c, id, mapping, file, by);
      return null;
    });
  }

  /** Evidence says which authorised sample was examined and where its fields, zone, basis, signs and fees are noted. */
  public void activate(String organisation, String name, String version, String evidence, String person) {
    requireText(evidence, "Evidence");
    requireText(person, "Person");
    database.inTransaction(c -> {
      UUID id = SourceService.organisation(c, organisation);
      Entry entry = MappingStore.all(c, id).stream()
          .filter(e -> e.mapping().name().equals(name) && e.mapping().version().equals(version)).findFirst()
          .orElseThrow(() -> new InvalidInputException("This version of the mapping is not registered"));
      require(!Independence.key(entry.editedBy()).equals(Independence.key(person)),
          "Somebody else has to activate what this person wrote");
      MappingStore.activate(c, id, entry, person, evidence);
      return null;
    });
  }

  public List<Entry> list(String organisation) {
    return database.inTransaction(c -> MappingStore.all(c, SourceService.organisation(c, organisation)));
  }
}
