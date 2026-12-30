package atlas.application;

import atlas.domain.CloseResult;
import atlas.ingestion.ValidationResult;

/** A stored run's parsed inputs and unrounded results, proven to give the stored report. */
public record Evidence(ValidationResult set, CloseResult result) {}
