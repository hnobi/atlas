package atlas.ingestion;

import java.time.Instant;
import java.time.LocalDate;

/** What a source says about one file: where it came from and exactly what it contains. */
public record BatchManifest(
    Role role,
    String organisation,
    String book,
    LocalDate session,
    String file,
    String producingSystem,
    String exportId,
    Instant exportedAt,
    Instant receivedAt,
    String sha256,
    int rowCount,
    String mappingVersion,
    String coverage) {}
