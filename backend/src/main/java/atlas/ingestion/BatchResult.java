package atlas.ingestion;

import java.util.List;

/** What happened to one file. Rows are null if the file could not be read as the attested CSV. */
public record BatchResult(BatchManifest manifest, List<BatchRow> rows) {}
