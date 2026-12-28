package com.geopolitical_dude.be_service.domain;

import java.time.Instant;
import java.time.LocalDate;

/**
 * A {@link GeoEvent} that passed all validation gates, enriched with UTC timestamps,
 * geographic precision level, confidence score, and deterministic canonical {@code eventHash}.
 */
public record ValidatedGeoEvent(
		GeoEvent event,
		String normalizedTitle,
		LocalDate utcEventDate,
		Instant eventTimestampUtc,
		PrecisionLevel precisionLevel,
		double confidenceScore,
		String eventHash) {
}
