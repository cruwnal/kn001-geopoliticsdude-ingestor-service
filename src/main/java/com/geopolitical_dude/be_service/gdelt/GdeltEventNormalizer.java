package com.geopolitical_dude.be_service.gdelt;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.geopolitical_dude.be_service.domain.GeoEvent;
import com.geopolitical_dude.be_service.domain.Region;
import com.geopolitical_dude.be_service.domain.SeverityPolicy;

/**
 * Normalizes and filters raw GDELT 2.0 export rows. Rows are dropped when malformed, duplicated, or located
 * outside every {@link Region}. Never throws on bad input.
 */
@Component
class GdeltEventNormalizer {

	/** Column count of a GDELT 2.0 events export row. */
	static final int COLUMN_COUNT = 61;

	private static final int GLOBAL_EVENT_ID = 0;
	private static final int SQL_DATE = 1;
	private static final int ACTOR1_NAME = 6;
	private static final int ACTOR2_NAME = 16;
	private static final int EVENT_CODE = 26;
	private static final int GOLDSTEIN_SCALE = 30;
	private static final int NUM_SOURCES = 32;
	private static final int AVG_TONE = 34;
	private static final int ACTOR1_GEO_COUNTRY = 37;
	private static final int ACTOR2_GEO_COUNTRY = 45;
	private static final int ACTION_GEO_TYPE = 51;
	private static final int ACTION_GEO_FULL_NAME = 52;
	private static final int ACTION_GEO_COUNTRY = 53;
	private static final int ACTION_GEO_LAT = 56;
	private static final int ACTION_GEO_LONG = 57;
	private static final int DATE_ADDED = 59;
	private static final int SOURCE_URL = 60;

	private static final int MAX_TEXT = 255;
	private static final int MAX_TITLE = 512;
	private static final int MAX_URL = 2048;

	private static final Pattern FILE_EXTENSION = Pattern.compile("(?i)\\.(?:html?|shtml|php|aspx?|jsp|amp|xml)$");
	private static final Pattern TRAILING_DATE_SLUG = Pattern.compile("(?:[-_]\\d{4}[-_]\\d{2}[-_]\\d{2})+$");
	private static final Pattern TRAILING_ID_SLUG = Pattern.compile("(?:[-_](?:\\d{5,}|[a-f0-9]{8,}))+$", Pattern.CASE_INSENSITIVE);
	private static final Pattern SLUG_SEPARATORS = Pattern.compile("[-_\\s]+");
	private static final Pattern ALPHA_WORD = Pattern.compile("[\\p{L}]{2,}");

	/** Returns a row handler for one file; it remembers ids so each event is emitted at most once. */
	Consumer<String[]> rowHandler(Consumer<GeoEvent> sink) {
		var seenIds = new HashSet<Long>();
		return columns -> normalize(columns)
				.filter(event -> seenIds.add(event.id()))
				.ifPresent(sink);
	}

	Optional<GeoEvent> normalize(String[] c) {
		if (c == null || c.length < COLUMN_COUNT) {
			return Optional.empty();
		}
		var id = GdeltFields.positiveLong(c[GLOBAL_EVENT_ID]);
		var date = GdeltFields.date(c[SQL_DATE]);
		var eventCode = GdeltFields.cameoCode(c[EVENT_CODE]);
		var country = GdeltFields.firstFips(c[ACTION_GEO_COUNTRY], c[ACTOR1_GEO_COUNTRY], c[ACTOR2_GEO_COUNTRY]);
		if (id.isEmpty() || date.isEmpty() || eventCode.isEmpty() || country.isEmpty()) {
			return Optional.empty();
		}
		var region = Region.fromFips(country.get());
		if (region.isEmpty()) {
			return Optional.empty();
		}

		Double goldstein = GdeltFields.decimal(c[GOLDSTEIN_SCALE], -10.0, 10.0);
		Integer numSources = GdeltFields.integer(c[NUM_SOURCES]);

		// Coordinates are only meaningful as a pair.
		Double lat = GdeltFields.decimal(c[ACTION_GEO_LAT], -90.0, 90.0);
		Double lon = GdeltFields.decimal(c[ACTION_GEO_LONG], -180.0, 180.0);
		if (lat == null || lon == null) {
			lat = null;
			lon = null;
		}

		Integer rawGeoType = GdeltFields.integer(c[ACTION_GEO_TYPE]);
		Integer geoType = (rawGeoType != null && rawGeoType >= 1 && rawGeoType <= 5) ? rawGeoType : null;

		String code = eventCode.get();
		String actor1 = GdeltFields.text(c[ACTOR1_NAME], MAX_TEXT);
		String actor2 = GdeltFields.text(c[ACTOR2_NAME], MAX_TEXT);
		String locationName = GdeltFields.text(c[ACTION_GEO_FULL_NAME], MAX_TEXT);
		String sourceUrl = GdeltFields.text(c[SOURCE_URL], MAX_URL);
		String rawTimestamp = GdeltFields.text(c[DATE_ADDED], 64);
		if (rawTimestamp == null) {
			rawTimestamp = GdeltFields.text(c[SQL_DATE], 32);
		}
		String title = deriveTitle(sourceUrl, actor1, actor2, code, locationName);

		return Optional.of(new GeoEvent(
				id.get(),
				date.get(),
				code,
				country.get(),
				region.get(),
				SeverityPolicy.classify(code.substring(0, 2), goldstein, numSources),
				actor1,
				actor2,
				goldstein,
				numSources,
				GdeltFields.decimal(c[AVG_TONE], -100.0, 100.0),
				lat,
				lon,
				locationName,
				sourceUrl,
				GeoEvent.DEFAULT_SOURCE,
				title,
				rawTimestamp,
				geoType));
	}

	static String deriveTitle(String sourceUrl, String actor1, String actor2, String eventCode, String locationName) {
		String slugTitle = extractHeadlineFromUrl(sourceUrl);
		if (slugTitle != null) {
			return truncate(slugTitle, MAX_TITLE);
		}
		if (actor1 == null && actor2 == null) {
			return locationName;
		}
		String action = cameoRootAction(eventCode.substring(0, 2));
		StringBuilder sb = new StringBuilder();
		if (actor1 != null && actor2 != null) {
			sb.append(actor1).append(' ').append(action).append(" involving ").append(actor2);
		}
		else if (actor1 != null) {
			sb.append(actor1).append(' ').append(action);
		}
		else {
			sb.append(action).append(" involving ").append(actor2);
		}
		if (locationName != null) {
			sb.append(" in ").append(locationName);
		}
		return truncate(sb.toString(), MAX_TITLE);
	}

	static String extractHeadlineFromUrl(String sourceUrl) {
		if (sourceUrl == null || sourceUrl.isBlank()) {
			return null;
		}
		try {
			URI uri = new URI(sourceUrl.strip());
			String rawPath = uri.getRawPath();
			if (rawPath == null || rawPath.isBlank()) {
				return null;
			}
			String[] segments = rawPath.split("/");
			int checked = 0;
			for (int i = segments.length - 1; i >= 0 && checked < 2; i--) {
				String segment = segments[i].strip();
				if (segment.isEmpty()) {
					continue;
				}
				checked++;
				String decoded = decodePercentSafe(segment);
				String stripped = FILE_EXTENSION.matcher(decoded).replaceFirst("");
				stripped = TRAILING_DATE_SLUG.matcher(stripped).replaceFirst("");
				stripped = TRAILING_ID_SLUG.matcher(stripped).replaceFirst("");
				String candidate = SLUG_SEPARATORS.matcher(stripped).replaceAll(" ").strip();
				if (countAlphaWords(candidate) >= 3) {
					return candidate;
				}
			}
			return null;
		}
		catch (URISyntaxException _) {
			return null;
		}
	}

	private static String decodePercentSafe(String segment) {
		try {
			return URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
		}
		catch (IllegalArgumentException _) {
			return segment;
		}
	}

	private static int countAlphaWords(String text) {
		if (text.isEmpty()) {
			return 0;
		}
		int count = 0;
		Matcher matcher = ALPHA_WORD.matcher(text);
		while (matcher.find()) {
			count++;
		}
		return count;
	}

	private static String cameoRootAction(String rootCode) {
		return switch (rootCode) {
			case "01" -> "public statement";
			case "02" -> "diplomatic appeal";
			case "03" -> "diplomatic intent";
			case "04" -> "diplomatic consultation";
			case "05" -> "diplomatic cooperation";
			case "06" -> "material cooperation";
			case "07" -> "aid provision";
			case "08" -> "concession";
			case "09" -> "investigation";
			case "10" -> "formal demand";
			case "11" -> "disapproval";
			case "12" -> "rejection";
			case "13" -> "threat";
			case "14" -> "protest";
			case "15" -> "military posture";
			case "16" -> "reduced relations";
			case "17" -> "coercion";
			case "18" -> "assault";
			case "19" -> "military force";
			case "20" -> "mass violence";
			default -> "event";
		};
	}

	private static String truncate(String value, int maxLength) {
		if (value == null) {
			return null;
		}
		String trimmed = value.strip();
		if (trimmed.isEmpty()) {
			return null;
		}
		return trimmed.length() > maxLength ? trimmed.substring(0, maxLength) : trimmed;
	}
}
