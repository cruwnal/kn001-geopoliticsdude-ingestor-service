package com.geopolitical_dude.be_service.ingestion;

import java.util.List;

import com.geopolitical_dude.be_service.domain.QuarantinedGeoEvent;

/** Port for persisting rejected candidate events to {@code public.geo_events_quarantine}. */
public interface QuarantineStore {

	void saveAll(List<QuarantinedGeoEvent> quarantinedEvents);
}
