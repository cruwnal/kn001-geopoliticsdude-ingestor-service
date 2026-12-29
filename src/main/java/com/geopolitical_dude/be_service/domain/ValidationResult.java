package com.geopolitical_dude.be_service.domain;

/** Outcome of validating a candidate {@link GeoEvent}. */
public sealed interface ValidationResult permits ValidationResult.Accepted, ValidationResult.Rejected {

	record Accepted(ValidatedGeoEvent event) implements ValidationResult {
	}

	record Rejected(QuarantinedGeoEvent quarantine) implements ValidationResult {
	}
}
