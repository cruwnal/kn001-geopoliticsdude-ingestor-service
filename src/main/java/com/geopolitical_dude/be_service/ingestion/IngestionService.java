package com.geopolitical_dude.be_service.ingestion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geopolitical_dude.be_service.domain.GeoEvent;
import com.geopolitical_dude.be_service.domain.QuarantinedGeoEvent;
import com.geopolitical_dude.be_service.domain.RejectReason;
import com.geopolitical_dude.be_service.domain.ValidatedGeoEvent;
import com.geopolitical_dude.be_service.domain.ValidationResult;
import com.geopolitical_dude.be_service.validation.GeoEventValidator;

/** Use case: ingest the newest export unless it was already processed. */
@Service
public class IngestionService {

	private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

	private final ExportFeed feed;
	private final GeoEventValidator validator;
	private final EventStore store;
	private final QuarantineStore quarantineStore;
	private final ProcessedExports processed;

	public IngestionService(
			ExportFeed feed,
			GeoEventValidator validator,
			EventStore store,
			QuarantineStore quarantineStore,
			ProcessedExports processed) {
		this.feed = feed;
		this.validator = validator;
		this.store = store;
		this.quarantineStore = quarantineStore;
		this.processed = processed;
	}

	/** Atomic: accepted events, quarantined records, and the processed marker commit together, or none do. */
	@Transactional
	public Optional<IngestionSummary> ingestLatest() {
		long startNanos = System.nanoTime();
		var latest = feed.latest();
		if (latest.isEmpty()) {
			log.info("Ingestion run summary: status=NO_EXPORT fetched=0 accepted=0 inserted=0 duplicates=0 quarantined=0 reasons={} durationMs={}",
					Map.of(), elapsedMs(startNanos));
			return Optional.empty();
		}
		ExportRef export = latest.get();
		if (processed.contains(export.name())) {
			log.info("Ingestion run summary: export={} status=SKIPPED_PROCESSED fetched=0 accepted=0 inserted=0 duplicates=0 quarantined=0 reasons={} durationMs={}",
					export.name(), Map.of(), elapsedMs(startNanos));
			return Optional.empty();
		}

		List<GeoEvent> candidates = new ArrayList<>();
		feed.read(export, candidates::add);

		List<ValidatedGeoEvent> uniqueAccepted = new ArrayList<>();
		List<QuarantinedGeoEvent> quarantined = new ArrayList<>();
		Set<String> seenHashes = new HashSet<>();
		EnumMap<RejectReason, Integer> rejectCounts = new EnumMap<>(RejectReason.class);
		int acceptedCount = 0;
		int batchDuplicates = 0;

		for (GeoEvent candidate : candidates) {
			switch (validator.validate(candidate)) {
				case ValidationResult.Accepted accepted -> {
					acceptedCount++;
					if (seenHashes.add(accepted.event().eventHash())) {
						uniqueAccepted.add(accepted.event());
					}
					else {
						batchDuplicates++;
					}
				}
				case ValidationResult.Rejected rejected -> {
					QuarantinedGeoEvent q = rejected.quarantine();
					quarantined.add(q);
					rejectCounts.merge(q.rejectReason(), 1, Integer::sum);
				}
			}
		}

		int inserted = store.saveAll(uniqueAccepted);
		int dbDuplicates = Math.max(0, uniqueAccepted.size() - inserted);
		int totalDuplicates = batchDuplicates + dbDuplicates;

		quarantineStore.saveAll(quarantined);
		processed.add(export.name());

		long durationMs = elapsedMs(startNanos);
		Map<RejectReason, Integer> immutableRejectCounts = Collections.unmodifiableMap(rejectCounts);
		log.info("Ingestion run summary: export={} fetched={} accepted={} inserted={} duplicates={} quarantined={} reasons={} durationMs={}",
				export.name(), candidates.size(), acceptedCount, inserted, totalDuplicates, quarantined.size(),
				immutableRejectCounts, durationMs);

		return Optional.of(new IngestionSummary(
				export.name(),
				candidates.size(),
				acceptedCount,
				inserted,
				totalDuplicates,
				quarantined.size(),
				immutableRejectCounts,
				durationMs));
	}

	private static long elapsedMs(long startNanos) {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
	}
}
