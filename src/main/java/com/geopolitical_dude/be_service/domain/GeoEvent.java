package com.geopolitical_dude.be_service.domain;

import java.time.LocalDate;

/**
 * A normalized candidate event from an ingestion feed. Actor, metric, coordinate, location, URL,
 * title, timestamp, and geo-precision hint components may be {@code null}.
 */
public record GeoEvent(
		long id,
		LocalDate eventDate,
		String eventCode,
		String countryCode,
		Region region,
		Severity severity,
		String actor1Name,
		String actor2Name,
		Double goldsteinScale,
		Integer numSources,
		Double avgTone,
		Double latitude,
		Double longitude,
		String locationName,
		String sourceUrl,
		String source,
		String title,
		String rawTimestamp,
		Integer geoType) {

	public static final String DEFAULT_SOURCE = "GDELT";

	/** Convenience constructor preserving the original 15-field signature. */
	public GeoEvent(
			long id,
			LocalDate eventDate,
			String eventCode,
			String countryCode,
			Region region,
			Severity severity,
			String actor1Name,
			String actor2Name,
			Double goldsteinScale,
			Integer numSources,
			Double avgTone,
			Double latitude,
			Double longitude,
			String locationName,
			String sourceUrl) {
		this(id, eventDate, eventCode, countryCode, region, severity, actor1Name, actor2Name,
				goldsteinScale, numSources, avgTone, latitude, longitude, locationName, sourceUrl,
				DEFAULT_SOURCE, null, eventDate == null ? null : eventDate.toString(), null);
	}
}
