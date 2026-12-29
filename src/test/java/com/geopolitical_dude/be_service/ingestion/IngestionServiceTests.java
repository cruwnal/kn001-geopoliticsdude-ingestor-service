package com.geopolitical_dude.be_service.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.geopolitical_dude.be_service.domain.GeoEvent;
import com.geopolitical_dude.be_service.domain.QuarantinedGeoEvent;
import com.geopolitical_dude.be_service.domain.Region;
import com.geopolitical_dude.be_service.domain.RejectReason;
import com.geopolitical_dude.be_service.domain.Severity;
import com.geopolitical_dude.be_service.domain.ValidatedGeoEvent;
import com.geopolitical_dude.be_service.validation.GeoEventValidator;
import com.geopolitical_dude.be_service.validation.ValidationProperties;

class IngestionServiceTests {

	private static final ExportRef EXPORT = new ExportRef("a.export.CSV.zip", URI.create("https://x/a.export.CSV.zip"));
	private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-28T16:00:00Z"), ZoneOffset.UTC);

	private final FakeFeed feed = new FakeFeed();
	private final GeoEventValidator validator = new GeoEventValidator(ValidationProperties.defaults(), FIXED_CLOCK);
	private final FakeStore store = new FakeStore();
	private final FakeQuarantineStore quarantineStore = new FakeQuarantineStore();
	private final FakeProcessed processed = new FakeProcessed();
	private final IngestionService service = new IngestionService(feed, validator, store, quarantineStore, processed);

	@Test
	void validatesStoresAcceptedRoutesRejectedToQuarantineAndDeduplicates() {
		feed.latest = Optional.of(EXPORT);
		feed.events = List.of(
				validEvent(1L, "Ukrainian air defense intercepts drones over Kyiv power grid", 50.4501, 30.5234),
				// Same UTC date, same 1dp coords (50.5, 30.5), same canonical alphanumeric title -> in-batch duplicate
				validEvent(2L, "  Ukrainian  Air-Defense  Intercepts Drones Over Kyiv Power Grid! ", 50.4611, 30.5311),
				validEvent(3L, "Israeli artillery targets militant site near Tyre Lebanon", 33.2705, 35.2038),
				// Rejected: SHORT_TITLE
				new GeoEvent(4L, LocalDate.of(2026, 12, 28), "190", "UP", Region.EEUR, Severity.HIGH,
						"UKRAINE", null, -5.0, 2, -2.0, 50.45, 30.52, "Kyiv, Ukraine",
						"https://reuters.com/world/a", "GDELT", "Too short", "20261228150000", 4),
				// Rejected: INVALID_COORDS
				new GeoEvent(5L, LocalDate.of(2026, 12, 28), "190", "UP", Region.EEUR, Severity.HIGH,
						"UKRAINE", "RUSSIA", -5.0, 2, -2.0, 0.0, 0.0, "Kyiv, Ukraine",
						"https://reuters.com/world/b", "GDELT",
						"Artillery exchange reported near Kharkiv border crossing", "20261228150000", 4),
				// Rejected: NOISE_KEYWORD
				new GeoEvent(6L, LocalDate.of(2026, 12, 28), "040", "UP", Region.EEUR, Severity.LOW,
						"UKRAINE", null, 0.0, 2, 0.0, 50.45, 30.52, "Kyiv, Ukraine",
						"https://reuters.com/world/c", "GDELT",
						"Daily Briefing: Eastern Europe overnight energy outlook", "20261228150000", 4));

		var summary = service.ingestLatest();

		assertThat(summary).hasValueSatisfying(s -> {
			assertThat(s.exportName()).isEqualTo(EXPORT.name());
			assertThat(s.fetched()).isEqualTo(6);
			assertThat(s.accepted()).isEqualTo(3);
			assertThat(s.inserted()).isEqualTo(2);
			assertThat(s.duplicates()).isEqualTo(1);
			assertThat(s.quarantined()).isEqualTo(3);
			assertThat(s.rejectCounts())
					.containsEntry(RejectReason.SHORT_TITLE, 1)
					.containsEntry(RejectReason.INVALID_COORDS, 1)
					.containsEntry(RejectReason.NOISE_KEYWORD, 1);
		});
		assertThat(store.stored).extracting(v -> v.event().id()).containsExactly(1L, 3L);
		assertThat(quarantineStore.stored).extracting(QuarantinedGeoEvent::rejectReason)
				.containsExactly(RejectReason.SHORT_TITLE, RejectReason.INVALID_COORDS, RejectReason.NOISE_KEYWORD);
		assertThat(processed.names).containsExactly(EXPORT.name());
	}

	@Test
	void countsDatabaseConflictDuplicatesOnRepollAcrossExports() {
		feed.latest = Optional.of(EXPORT);
		feed.events = List.of(
				validEvent(10L, "Ukrainian air defense intercepts drones over Kyiv power grid", 50.4501, 30.5234));
		service.ingestLatest();

		ExportRef secondExport = new ExportRef("b.export.CSV.zip", URI.create("https://x/b.export.CSV.zip"));
		feed.latest = Optional.of(secondExport);
		feed.events = List.of(
				// Different GDELT ID but identical canonical hash already in DB
				validEvent(11L, "Ukrainian air defense intercepts drones over Kyiv power grid", 50.4502, 30.5235));

		var secondSummary = service.ingestLatest();

		assertThat(secondSummary).hasValueSatisfying(s -> {
			assertThat(s.fetched()).isEqualTo(1);
			assertThat(s.accepted()).isEqualTo(1);
			assertThat(s.inserted()).isZero();
			assertThat(s.duplicates()).isEqualTo(1);
			assertThat(s.quarantined()).isZero();
		});
		assertThat(store.stored).hasSize(1);
	}

	@Test
	void skipsAlreadyProcessedExport() {
		feed.latest = Optional.of(EXPORT);
		feed.events = List.of(validEvent(1L, "Ukrainian air defense intercepts drones over Kyiv power grid", 50.45, 30.52));
		processed.names.add(EXPORT.name());

		assertThat(service.ingestLatest()).isEmpty();

		assertThat(feed.readCalls).isZero();
		assertThat(store.stored).isEmpty();
		assertThat(quarantineStore.stored).isEmpty();
	}

	@Test
	void doesNothingWhenFeedListsNoExport() {
		feed.latest = Optional.empty();

		assertThat(service.ingestLatest()).isEmpty();

		assertThat(store.stored).isEmpty();
		assertThat(quarantineStore.stored).isEmpty();
		assertThat(processed.names).isEmpty();
	}

	@Test
	void doesNotMarkProcessedWhenStoreFails() {
		feed.latest = Optional.of(EXPORT);
		feed.events = List.of(validEvent(1L, "Ukrainian air defense intercepts drones over Kyiv power grid", 50.45, 30.52));
		store.fail = true;

		assertThatThrownBy(service::ingestLatest).isInstanceOf(IllegalStateException.class);

		assertThat(processed.names).isEmpty();
	}

	private static GeoEvent validEvent(long id, String title, double lat, double lon) {
		return new GeoEvent(
				id, LocalDate.of(2026, 12, 28), "190", "UP", Region.EEUR, Severity.HIGH,
				"UKRAINE", "RUSSIA", -8.0, 5, -4.5,
				lat, lon, "Kyiv, Ukraine", "https://www.reuters.com/world/europe/kyiv-drones-2026-12-28/",
				"GDELT", title, "20261228150000", 4);
	}

	private static final class FakeFeed implements ExportFeed {

		Optional<ExportRef> latest = Optional.empty();
		List<GeoEvent> events = List.of();
		int readCalls;

		@Override
		public Optional<ExportRef> latest() {
			return latest;
		}

		@Override
		public void read(ExportRef export, Consumer<GeoEvent> sink) {
			readCalls++;
			events.forEach(sink);
		}
	}

	private static final class FakeStore implements EventStore {

		final List<ValidatedGeoEvent> stored = new ArrayList<>();
		final Set<String> storedHashes = new HashSet<>();
		final Set<Long> storedIds = new HashSet<>();
		boolean fail;

		@Override
		public int saveAll(List<ValidatedGeoEvent> events) {
			if (fail) {
				throw new IllegalStateException("db down");
			}
			int inserted = 0;
			for (ValidatedGeoEvent event : events) {
				if (storedIds.contains(event.event().id()) || storedHashes.contains(event.eventHash())) {
					continue;
				}
				storedIds.add(event.event().id());
				storedHashes.add(event.eventHash());
				stored.add(event);
				inserted++;
			}
			return inserted;
		}
	}

	private static final class FakeQuarantineStore implements QuarantineStore {

		final List<QuarantinedGeoEvent> stored = new ArrayList<>();

		@Override
		public void saveAll(List<QuarantinedGeoEvent> quarantinedEvents) {
			stored.addAll(quarantinedEvents);
		}
	}

	private static final class FakeProcessed implements ProcessedExports {

		final Set<String> names = new HashSet<>();

		@Override
		public boolean contains(String exportName) {
			return names.contains(exportName);
		}

		@Override
		public void add(String exportName) {
			names.add(exportName);
		}
	}
}
