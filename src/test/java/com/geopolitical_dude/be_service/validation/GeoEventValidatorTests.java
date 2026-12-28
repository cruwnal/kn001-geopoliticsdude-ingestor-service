package com.geopolitical_dude.be_service.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.geopolitical_dude.be_service.domain.GeoEvent;
import com.geopolitical_dude.be_service.domain.PrecisionLevel;
import com.geopolitical_dude.be_service.domain.Region;
import com.geopolitical_dude.be_service.domain.RejectReason;
import com.geopolitical_dude.be_service.domain.Severity;
import com.geopolitical_dude.be_service.domain.ValidationResult;

class GeoEventValidatorTests {

	private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-28T16:00:00Z"), ZoneOffset.UTC);

	private final GeoEventValidator validator = new GeoEventValidator(ValidationProperties.defaults(), FIXED_CLOCK);

	@Test
	void acceptsHighSignalCityEventAndComputesDeterministicHash() {
		GeoEvent event = validEvent(
				101L,
				"  Ukrainian   Air Defense Intercepts   Russian Drones Over Kyiv  ",
				50.4501, 30.5234,
				"Kyiv, Ukraine", 4,
				"2026-12-28T15:30:00Z",
				"https://www.reuters.com/world/europe/ukraine-air-defense-kyiv-2026-12-28/");

		ValidationResult result = validator.validate(event);

		assertThat(result).isInstanceOf(ValidationResult.Accepted.class);
		var accepted = ((ValidationResult.Accepted) result).event();
		assertThat(accepted.normalizedTitle()).isEqualTo("Ukrainian Air Defense Intercepts Russian Drones Over Kyiv");
		assertThat(accepted.utcEventDate()).isEqualTo(LocalDate.of(2026, 12, 28));
		assertThat(accepted.eventTimestampUtc()).isEqualTo(Instant.parse("2026-12-28T15:30:00Z"));
		assertThat(accepted.precisionLevel()).isEqualTo(PrecisionLevel.CITY);
		assertThat(accepted.confidenceScore()).isGreaterThanOrEqualTo(0.85);
		assertThat(accepted.eventHash()).hasSize(64).matches("[0-9a-f]{64}");
	}

	@Test
	void tagsSitePrecisionForSpecificFacilityLocations() {
		GeoEvent event = validEvent(
				102L,
				"Artillery shelling reported near Zaporizhzhia Nuclear Power Plant",
				47.5083, 34.5858,
				"Zaporizhzhia Nuclear Power Plant, Ukraine", 4,
				"20261228150000",
				"https://www.reuters.com/world/europe/shelling-near-zaporizhzhia-plant/");

		var accepted = ((ValidationResult.Accepted) validator.validate(event)).event();
		assertThat(accepted.precisionLevel()).isEqualTo(PrecisionLevel.SITE);
		assertThat(accepted.confidenceScore()).isGreaterThanOrEqualTo(0.95);
	}

	@Test
	void rejectsNullBlankAndShortTitlesAfterWhitespaceNormalization() {
		assertRejected(withTitle(null), RejectReason.SHORT_TITLE);
		assertRejected(withTitle("   \t\n  "), RejectReason.SHORT_TITLE);
		assertRejected(withTitle("Short news title"), RejectReason.SHORT_TITLE); // 16 chars
		assertRejected(withTitle("   Short   \t  title   "), RejectReason.SHORT_TITLE); // 11 chars after collapse
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"Opinion: Why sanctions alone will not stop regional escalation",
			"Daily Briefing: Eastern Europe and Middle East overnight wrap",
			"Geopolitics Podcast Episode 42: Inside South China Sea patrols",
			"Sponsored Promo: Subscribe now to our global intelligence digest",
			"Weekly Roundup: Five major stories from the Middle East",
			"Editorial: The case for renewed diplomatic talks in Geneva"
	})
	void rejectsObviousNoiseAndRoundupTitles(String noisyTitle) {
		assertRejected(withTitle(noisyTitle), RejectReason.NOISE_KEYWORD);
	}

	@Test
	void rejectsNoiseUrlPathsEvenWhenSlugLooksNeutral() {
		GeoEvent opinionUrl = validEvent(
				103L,
				"Sanctions impact on energy exports across Eastern Europe",
				50.4501, 30.5234,
				"Kyiv, Ukraine", 4,
				"20261228150000",
				"https://www.example.com/2026/12/28/opinion/sanctions-impact-energy-exports.html");

		GeoEvent podcastUrl = validEvent(
				104L,
				"Naval deployments increase near Strait of Hormuz",
				26.5667, 56.2500,
				"Strait of Hormuz, Iran", 4,
				"20261228150000",
				"https://www.example.com/podcasts/naval-deployments-hormuz/");

		assertRejected(opinionUrl, RejectReason.NOISE_KEYWORD);
		assertRejected(podcastUrl, RejectReason.NOISE_KEYWORD);
	}

	@Test
	void doesNotFalsePositiveOnPublicOpinionPollsOrMilitaryBriefings() {
		GeoEvent pollEvent = validEvent(
				105L,
				"Public opinion poll in Kyiv shows strong support for defense funding",
				50.4501, 30.5234,
				"Kyiv, Ukraine", 4,
				"20261228150000",
				"https://www.reuters.com/world/europe/kyiv-poll-defense-funding/");
		GeoEvent militaryBriefing = validEvent(
				106L,
				"Defense ministry briefing confirms intercept of ballistic missiles near Odessa",
				46.4825, 30.7233,
				"Odessa, Ukraine", 4,
				"20261228150000",
				"https://www.reuters.com/world/europe/odessa-missile-intercept/");

		assertThat(validator.validate(pollEvent)).isInstanceOf(ValidationResult.Accepted.class);
		assertThat(validator.validate(militaryBriefing)).isInstanceOf(ValidationResult.Accepted.class);
	}

	@Test
	void rejectsInvalidMissingOutOfRangeAndZeroZeroCoordinates() {
		assertRejected(withCoords(null, 30.5), RejectReason.INVALID_COORDS);
		assertRejected(withCoords(50.4, null), RejectReason.INVALID_COORDS);
		assertRejected(withCoords(Double.NaN, 30.5), RejectReason.INVALID_COORDS);
		assertRejected(withCoords(Double.POSITIVE_INFINITY, 30.5), RejectReason.INVALID_COORDS);
		assertRejected(withCoords(90.0001, 30.5), RejectReason.INVALID_COORDS);
		assertRejected(withCoords(-90.0001, 30.5), RejectReason.INVALID_COORDS);
		assertRejected(withCoords(50.4, 180.0001), RejectReason.INVALID_COORDS);
		assertRejected(withCoords(50.4, -180.0001), RejectReason.INVALID_COORDS);
		assertRejected(withCoords(0.0, 0.0), RejectReason.INVALID_COORDS);
		assertRejected(withCoords(-0.0, 0.0), RejectReason.INVALID_COORDS);
	}

	@Test
	void rejectsNullUnparseableAndFutureTimestampsAndNormalizesOffsetsToUtc() {
		assertRejected(withTimestamp(null, null), RejectReason.INVALID_TIMESTAMP);
		assertRejected(withTimestamp("   ", null), RejectReason.INVALID_TIMESTAMP);
		assertRejected(withTimestamp("not-a-timestamp", null), RejectReason.INVALID_TIMESTAMP);
		assertRejected(withTimestamp("20260230120000", null), RejectReason.INVALID_TIMESTAMP); // Feb 30 invalid
		// Clock is 2026-12-28T16:00:00Z -> +6h = 22:00:00Z; +6h1s must reject
		assertRejected(withTimestamp("2026-12-28T22:00:01Z", LocalDate.of(2026, 12, 28)),
				RejectReason.INVALID_TIMESTAMP);

		// Exactly +6h boundary is accepted
		ValidationResult atBoundary = validator.validate(
				withTimestamp("2026-12-28T22:00:00Z", LocalDate.of(2026, 12, 28)));
		assertThat(atBoundary).isInstanceOf(ValidationResult.Accepted.class);

		// Non-UTC offset crossing midnight normalizes to UTC instant and UTC date
		ValidationResult offsetResult = validator.validate(
				withTimestamp("2026-12-27T23:30:00-05:00", LocalDate.of(2026, 12, 27)));
		assertThat(offsetResult).isInstanceOf(ValidationResult.Accepted.class);
		var accepted = ((ValidationResult.Accepted) offsetResult).event();
		assertThat(accepted.eventTimestampUtc()).isEqualTo(Instant.parse("2026-12-28T04:30:00Z"));
		assertThat(accepted.utcEventDate()).isEqualTo(LocalDate.of(2026, 12, 28));
	}

	@Test
	void rejectsCountryCentroidLowSignalEventBelowThreshold() {
		GeoEvent countryCentroid = new GeoEvent(
				200L, LocalDate.of(2026, 12, 28), "010", "IR", Region.MENA, Severity.LOW,
				"GOVERNMENT", null, 0.0, 1, -1.0,
				32.4279, 53.6880, "Iran", "https://example.org/news/article-123",
				"GDELT", "Government officials discuss economic policy in Iran", "20261228150000", 1);

		ValidationResult result = validator.validate(countryCentroid);

		assertThat(result).isInstanceOf(ValidationResult.Rejected.class);
		var quarantine = ((ValidationResult.Rejected) result).quarantine();
		assertThat(quarantine.rejectReason()).isEqualTo(RejectReason.LOW_CONFIDENCE);
		assertThat(quarantine.rawPayloadJson()).contains("\"precisionLevel\":\"COUNTRY\"");
		assertThat(quarantine.rawPayloadJson()).contains("\"rejectReason\":\"LOW_CONFIDENCE\"");
	}

	@Test
	void respectsConfiguredConfidenceThreshold() {
		// Country-centroid-only item even with strong actors/URL scores <= 0.54 (rejected at 0.55, accepted at 0.45)
		GeoEvent countryCentroidStrong = new GeoEvent(
				201L, LocalDate.of(2026, 12, 28), "040", "IR", Region.MENA, Severity.LOW,
				"UNITED STATES", "IRAN", 0.0, 4, -1.0,
				32.4279, 53.6880, "Iran", "https://www.reuters.com/world/middle-east/us-iran-talks-2026-12-28/",
				"GDELT", "United States and Iran diplomats hold indirect talks in Geneva", "20261228150000", 1);

		var strictValidator = new GeoEventValidator(new ValidationProperties(0.55, 18, Duration.ofHours(6)), FIXED_CLOCK);
		var relaxedValidator = new GeoEventValidator(new ValidationProperties(0.45, 18, Duration.ofHours(6)), FIXED_CLOCK);

		assertThat(strictValidator.validate(countryCentroidStrong)).isInstanceOf(ValidationResult.Rejected.class);
		var accepted = ((ValidationResult.Accepted) relaxedValidator.validate(countryCentroidStrong)).event();
		assertThat(accepted.precisionLevel()).isEqualTo(PrecisionLevel.COUNTRY);
		assertThat(accepted.confidenceScore()).isCloseTo(0.52, within(0.03));
	}

	@Test
	void computesIdenticalEventHashAcrossRoundingCasePunctuationAndWhitespace() {
		GeoEvent first = validEvent(
				301L,
				"Russia Launches Missile Strike on Kyiv Power Grid!",
				50.451, 30.521,
				"Kyiv, Ukraine", 4,
				"2026-12-28T10:00:00Z",
				"https://www.reuters.com/world/europe/strike-1/");
		GeoEvent second = validEvent(
				302L,
				"  russia   launches  missile-strike  on  kyiv  power  grid  ",
				50.469, 30.549, // both round to (50.5, 30.5) at 1 decimal place
				"Kyiv, Ukraine", 4,
				"2026-12-28T14:30:00Z",
				"https://www.apnews.com/article/strike-2/");

		var h1 = ((ValidationResult.Accepted) validator.validate(first)).event().eventHash();
		var h2 = ((ValidationResult.Accepted) validator.validate(second)).event().eventHash();

		assertThat(h1).isEqualTo(h2);
	}

	@Test
	void quarantinePayloadSanitizesNullBytesAndNonFiniteNumbersForJsonb() {
		GeoEvent malformed = new GeoEvent(
				401L, LocalDate.of(2026, 12, 28), "190", "UP", Region.EEUR, Severity.HIGH,
				"UKRAINE", "RUSSIA", Double.NaN, 2, -3.5,
				Double.NaN, 30.52, "Kyiv\0, Ukraine", "https://example.org/a",
				"GDELT", "Drone\0 strike reported \"near\" Kyiv\\center", "20261228150000", 4);

		var quarantine = ((ValidationResult.Rejected) validator.validate(malformed)).quarantine();

		assertThat(quarantine.rejectReason()).isEqualTo(RejectReason.INVALID_COORDS);
		assertThat(quarantine.rawTitle()).doesNotContain("\0");
		assertThat(quarantine.rawPayloadJson()).doesNotContain("\0");
		assertThat(quarantine.rawPayloadJson()).contains("\"latitude\":\"NaN\"");
		assertThat(quarantine.rawPayloadJson()).contains("\\\"near\\\"");
		assertThat(quarantine.rawPayloadJson()).contains("Kyiv\\\\center");
	}

	private void assertRejected(GeoEvent event, RejectReason expectedReason) {
		ValidationResult result = validator.validate(event);
		assertThat(result).isInstanceOf(ValidationResult.Rejected.class);
		assertThat(((ValidationResult.Rejected) result).quarantine().rejectReason()).isEqualTo(expectedReason);
	}

	private static GeoEvent validEvent(long id, String title, Double lat, Double lon, String location, Integer geoType,
			String rawTimestamp, String sourceUrl) {
		return new GeoEvent(
				id, LocalDate.of(2026, 12, 28), "190", "UP", Region.EEUR, Severity.HIGH,
				"UKRAINE", "RUSSIA", -8.5, 6, -5.0,
				lat, lon, location, sourceUrl,
				"GDELT", title, rawTimestamp, geoType);
	}

	private static GeoEvent withTitle(String title) {
		return validEvent(1L, title, 50.4501, 30.5234, "Kyiv, Ukraine", 4,
				"20261228150000", "https://www.reuters.com/world/europe/kyiv-defense/");
	}

	private static GeoEvent withCoords(Double lat, Double lon) {
		return validEvent(1L, "Ukrainian forces intercept drones over Kyiv substation", lat, lon, "Kyiv, Ukraine", 4,
				"20261228150000", "https://www.reuters.com/world/europe/kyiv-defense/");
	}

	private static GeoEvent withTimestamp(String rawTimestamp, LocalDate eventDate) {
		return new GeoEvent(
				1L, eventDate, "190", "UP", Region.EEUR, Severity.HIGH,
				"UKRAINE", "RUSSIA", -8.5, 6, -5.0,
				50.4501, 30.5234, "Kyiv, Ukraine", "https://www.reuters.com/world/europe/kyiv-defense/",
				"GDELT", "Ukrainian forces intercept drones over Kyiv substation", rawTimestamp, 4);
	}
}
