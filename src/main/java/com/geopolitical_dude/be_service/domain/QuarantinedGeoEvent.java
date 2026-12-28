package com.geopolitical_dude.be_service.domain;

/** A rejected candidate event routed to {@code public.geo_events_quarantine}. */
public record QuarantinedGeoEvent(
		String source,
		String rawTitle,
		String sourceUrl,
		RejectReason rejectReason,
		String rawPayloadJson) {
}
