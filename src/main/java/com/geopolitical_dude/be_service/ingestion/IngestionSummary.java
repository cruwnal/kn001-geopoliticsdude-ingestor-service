package com.geopolitical_dude.be_service.ingestion;

import java.util.Map;

import com.geopolitical_dude.be_service.domain.RejectReason;

/** Per-run counters returned and logged concisely at the end of each ingestion cycle. */
public record IngestionSummary(
		String exportName,
		int fetched,
		int accepted,
		int inserted,
		int duplicates,
		int quarantined,
		Map<RejectReason, Integer> rejectCounts,
		long durationMs) {
}
