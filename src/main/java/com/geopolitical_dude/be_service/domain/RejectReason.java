package com.geopolitical_dude.be_service.domain;

/** Validation rejection category persisted as {@code geo_events_quarantine.reject_reason}. */
public enum RejectReason {
	SHORT_TITLE,
	NOISE_KEYWORD,
	INVALID_COORDS,
	INVALID_TIMESTAMP,
	LOW_CONFIDENCE
}
