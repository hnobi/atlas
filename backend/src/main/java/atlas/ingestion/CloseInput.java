package atlas.ingestion;

import atlas.domain.Book;
import atlas.domain.Control;
import atlas.domain.ExternalValuation;
import atlas.domain.Policy;

public record CloseInput(Book book, Control control, Policy policy, ExternalValuation external) {}
