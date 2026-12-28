package com.geopolitical_dude.be_service.ingestion;

import java.util.List;

import com.geopolitical_dude.be_service.domain.ValidatedGeoEvent;

public interface EventStore {

	/**
	 * Persists validated events idempotently, ignoring duplicates by primary key or {@code event_hash}.
	 *
	 * @return number of rows newly inserted (excluding conflict-skipped duplicates)
	 */
	int saveAll(List<ValidatedGeoEvent> events);
}
