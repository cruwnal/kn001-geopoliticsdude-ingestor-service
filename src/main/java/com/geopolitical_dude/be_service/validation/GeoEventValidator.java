package com.geopolitical_dude.be_service.validation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.geopolitical_dude.be_service.domain.GeoEvent;
import com.geopolitical_dude.be_service.domain.PrecisionLevel;
import com.geopolitical_dude.be_service.domain.QuarantinedGeoEvent;
import com.geopolitical_dude.be_service.domain.RejectReason;
import com.geopolitical_dude.be_service.domain.ValidatedGeoEvent;
import com.geopolitical_dude.be_service.domain.ValidationResult;

/**
 * Stateless, deterministic validation, precision/confidence scoring, and canonical hashing gate
 * applied immediately before database persistence.
 */
@Service
public class GeoEventValidator {

	private static final double ZERO_COORD_EPSILON = 1e-9;

	private static final Pattern WHITESPACE = Pattern.compile("[\\p{Z}\\s]+");
	private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}&&[^\\r\\n\\t]]");
	private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
	private static final Pattern NON_ASCII_ALNUM = Pattern.compile("[^a-z0-9]");
	private static final Pattern NON_UNICODE_ALNUM = Pattern.compile("[^\\p{L}\\p{N}]");
	private static final Pattern WORD_TOKENS = Pattern.compile("[\\p{L}\\p{N}]+(?:['-][\\p{L}\\p{N}]+)*");
	private static final Pattern HAS_TWO_LETTERS = Pattern.compile(".*\\p{L}.*\\p{L}.*");

	// Noise/roundup phrases matched case-insensitively on normalized titles.
	// Guards against false positives on "public opinion" and "opinion poll/survey".
	private static final Pattern TITLE_NOISE_PATTERN = Pattern.compile(
			"(?i)(?<!public\\s)\\bopinion\\b(?!\\s+(?:poll|polls|survey|surveys))"
					+ "|\\b(?:op-ed|oped|editorial|commentary|columnist|guest\\s+essay|viewpoint)\\b"
					+ "|\\bletters?\\s+to\\s+the\\s+editor\\b"
					+ "|\\b(?:daily|morning|evening|afternoon|weekly|weekend)\\s+(?:briefing|brief|roundup|wrap|digest|recap|dispatch|newsletter)\\b"
					+ "|\\b(?:news\\s+roundup|news\\s+digest|roundup|morning\\s+read|what\\s+to\\s+know\\s+today|things\\s+to\\s+know|in\\s+case\\s+you\\s+missed\\s+it|icymi)\\b"
					+ "|\\b(?:podcast|podcasts|newsletter|newsletters|liveblog|live\\s+blog)\\b"
					+ "|\\b(?:promo|promos|promotional|sponsored|advertisement|advertorial|paid\\s+post|partner\\s+content|subscribe\\s+now|sign\\s+up\\s+for\\s+our|listen\\s+now|giveaway|discount\\s+code|horoscope|crossword|sudoku)\\b");

	// Dedicated noise/opinion/promo URL path segments or slugs.
	private static final Pattern URL_PATH_NOISE_PATTERN = Pattern.compile(
			"(?i)(?:^|/)(?:opinion|opinions|op-ed|oped|editorial|editorials|commentary|podcast|podcasts"
					+ "|newsletter|newsletters|sponsored|promo|promos|advertorial|liveblog|live-blog|roundup)(?:/|$)"
					+ "|(?i)(?:^|[/\\-_])(?:daily|morning|evening|weekly)[\\-_](?:briefing|roundup|wrap|digest|newsletter)(?:[/\\-_.]|$)");

	private static final Pattern SITE_LOCATION_PATTERN = Pattern.compile(
			"(?i)\\b(?:airport|airfield|airbase|air\\s+base|naval\\s+base|military\\s+base|army\\s+base|missile\\s+base"
					+ "|port|harbor|harbour|terminal|pier|shipyard|dockyard"
					+ "|embassy|consulate|ministry|parliament|palace|headquarters|compound|barracks"
					+ "|refinery|power\\s+plant|nuclear\\s+plant|nuclear\\s+power\\s+plant|substation|pipeline|dam|reservoir|bridge|crossing|border\\s+crossing|checkpoint"
					+ "|station|railway\\s+station|hospital|university|campus|stadium|camp|refugee\\s+camp|prison|facility|depot|factory|plant|strait|canal|island)\\b");

	private static final Pattern REGION_LOCATION_PATTERN = Pattern.compile(
			"(?i)\\b(?:oblast|oblast'|province|state|region|governorate|prefecture|district|county"
					+ "|republic|krai|kray|territory|canton|department|emirate|voivodeship|autonomous|rayon|raion|wilayat|provinces)\\b");

	private static final Set<String> GENERIC_ACTORS = Set.of(
			"GOVERNMENT", "MILITARY", "POLICE", "MEDIA", "PRESS", "CITIZEN", "CITIZENS",
			"PEOPLE", "PUBLIC", "BUSINESS", "COMPANY", "OFFICIAL", "OFFICIALS", "AUTHORITY", "AUTHORITIES",
			"REBEL", "REBELS", "PROTESTER", "PROTESTERS", "DEMONSTRATOR", "DEMONSTRATORS",
			"GROUP", "GROUPS", "SOLDIER", "SOLDIERS", "TROOPS", "FORCES", "ARMY",
			"CIVILIAN", "CIVILIANS", "RESIDENT", "RESIDENTS", "LEADER", "LEADERS",
			"MINISTER", "PRESIDENT", "SPOKESPERSON", "ANALYST", "EXPERT", "WORKER", "WORKERS",
			"STUDENT", "STUDENTS", "CRIMINAL", "SUSPECT", "VICTIM", "VICTIMS",
			"COURT", "JUDGE", "LAWYER", "PARTY", "OPPOSITION", "COALITION", "COMMUNITY", "ORGANIZATION", "AGENCY");

	private static final Set<String> TITLE_ENTITY_STOPWORDS = Set.of(
			"THE", "AND", "FOR", "WITH", "FROM", "INTO", "OVER", "UNDER", "AFTER", "BEFORE", "DURING",
			"ABOUT", "AGAINST", "BETWEEN", "NEAR", "INSIDE", "OUTSIDE", "THIS", "THAT", "THESE", "THOSE",
			"NEW", "MORE", "MOST", "SOME", "MANY", "STILL", "JUST", "SAYS", "SAID", "SAY", "REPORT", "REPORTS",
			"BREAKING", "UPDATE", "UPDATES", "ALERT", "NEWS", "TODAY", "YESTERDAY", "TOMORROW",
			"MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY",
			"JANUARY", "FEBRUARY", "MARCH", "APRIL", "MAY", "JUNE", "JULY", "AUGUST",
			"SEPTEMBER", "OCTOBER", "NOVEMBER", "DECEMBER", "AMID", "AHEAD", "ACROSS", "AROUND");

	private static final DateTimeFormatter GDELT_TIMESTAMP =
			DateTimeFormatter.ofPattern("uuuuMMddHHmmss").withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter GDELT_DATE =
			DateTimeFormatter.ofPattern("uuuuMMdd").withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter ISO_LOCAL_DATE_STRICT =
			DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter SPACE_LOCAL_DATETIME =
			DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter ISO_LOCAL_DATETIME_STRICT =
			DateTimeFormatter.ISO_LOCAL_DATE_TIME.withResolverStyle(ResolverStyle.STRICT);

	private final ValidationProperties properties;
	private final Clock clock;

	@Autowired
	public GeoEventValidator(ValidationProperties properties) {
		this(properties, Clock.systemUTC());
	}

	public GeoEventValidator(ValidationProperties properties, Clock clock) {
		this.properties = Objects.requireNonNull(properties, "properties must not be null");
		this.clock = Objects.requireNonNull(clock, "clock must not be null");
	}

	/**
	 * Validates, scores, and hashes a candidate {@link GeoEvent}.
	 * Never mutates shared state and never throws on malformed event content.
	 */
	public ValidationResult validate(GeoEvent event) {
		Objects.requireNonNull(event, "event must not be null");

		// 1. Title & content gate
		String normalizedTitle = normalizeWhitespace(event.title());
		if (normalizedTitle == null || normalizedTitle.length() < properties.minTitleLength()) {
			return reject(event, RejectReason.SHORT_TITLE,
					"Title is blank or shorter than " + properties.minTitleLength() + " characters",
					normalizedTitle, null, null, null);
		}
		Optional<String> noiseMatch = findNoiseMatch(normalizedTitle, event.sourceUrl());
		if (noiseMatch.isPresent()) {
			return reject(event, RejectReason.NOISE_KEYWORD,
					"Matched noise/roundup pattern: " + noiseMatch.get(),
					normalizedTitle, null, null, null);
		}

		// 2. Coordinate gate
		Double lat = event.latitude();
		Double lon = event.longitude();
		if (lat == null || lon == null || !Double.isFinite(lat) || !Double.isFinite(lon)) {
			return reject(event, RejectReason.INVALID_COORDS,
					"Missing or non-finite coordinates",
					normalizedTitle, null, null, null);
		}
		if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) {
			return reject(event, RejectReason.INVALID_COORDS,
					"Coordinates out of range: (" + lat + ", " + lon + ")",
					normalizedTitle, null, null, null);
		}
		if (Math.abs(lat) < ZERO_COORD_EPSILON && Math.abs(lon) < ZERO_COORD_EPSILON) {
			return reject(event, RejectReason.INVALID_COORDS,
					"Placeholder (0.0, 0.0) coordinates",
					normalizedTitle, null, null, null);
		}

		// 3. Timestamp gate (strict parse + UTC normalization + future skew check)
		Optional<ParsedTimestamp> parsedTs = parseTimestampToUtc(event.rawTimestamp());
		if (parsedTs.isEmpty()) {
			return reject(event, RejectReason.INVALID_TIMESTAMP,
					"Missing or unparseable timestamp",
					normalizedTitle, null, null, null);
		}
		Instant timestampUtc = parsedTs.get().utcInstant();
		Instant maxAllowed = clock.instant().plus(properties.maxFutureSkew());
		if (timestampUtc.isAfter(maxAllowed)) {
			return reject(event, RejectReason.INVALID_TIMESTAMP,
					"Timestamp exceeds max future skew of " + properties.maxFutureSkew(),
					normalizedTitle, timestampUtc, null, null);
		}
		LocalDate utcEventDate = resolveUtcEventDate(event.eventDate(), parsedTs.get());
		if (utcEventDate.atStartOfDay(ZoneOffset.UTC).toInstant().isAfter(maxAllowed)) {
			return reject(event, RejectReason.INVALID_TIMESTAMP,
					"Event date exceeds max future skew of " + properties.maxFutureSkew(),
					normalizedTitle, timestampUtc, null, null);
		}

		// 4. Precision & confidence scoring
		PrecisionLevel precisionLevel = classifyPrecision(event);
		double confidenceScore = calculateConfidence(event, normalizedTitle, precisionLevel);
		if (confidenceScore < properties.minConfidence()) {
			return reject(event, RejectReason.LOW_CONFIDENCE,
					String.format(Locale.ROOT, "Confidence %.2f below threshold %.2f (precision=%s)",
							confidenceScore, properties.minConfidence(), precisionLevel),
					normalizedTitle, timestampUtc, precisionLevel, confidenceScore);
		}

		// 5. Canonical deduplication hash
		String eventHash = computeEventHash(utcEventDate, lat, lon, normalizedTitle);
		return new ValidationResult.Accepted(new ValidatedGeoEvent(
				event, normalizedTitle, utcEventDate, timestampUtc, precisionLevel, confidenceScore, eventHash));
	}

	/** Normalizes control characters and collapses runs of whitespace to single ASCII spaces. */
	public static String normalizeWhitespace(String raw) {
		if (raw == null) {
			return null;
		}
		String cleaned = CONTROL_CHARS.matcher(raw).replaceAll("");
		String collapsed = WHITESPACE.matcher(cleaned).replaceAll(" ").strip();
		return collapsed.isEmpty() ? null : collapsed;
	}

	/**
	 * Deterministic SHA-256 hex digest from UTC event date + 1-decimal-place lat/lon +
	 * normalized lowercase alphanumeric title.
	 */
	public static String computeEventHash(LocalDate utcEventDate, double latitude, double longitude,
			String normalizedTitle) {
		String canonicalInput = utcEventDate.toString()
				+ "|" + roundOneDecimal(latitude)
				+ "|" + roundOneDecimal(longitude)
				+ "|" + canonicalAlphanumericTitle(normalizedTitle);
		try {
			MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
			byte[] digest = sha256.digest(canonicalInput.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
		}
	}

	static String roundOneDecimal(double value) {
		BigDecimal rounded = BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP);
		if (rounded.compareTo(BigDecimal.ZERO) == 0) {
			return "0.0";
		}
		return rounded.toPlainString();
	}

	static String canonicalAlphanumericTitle(String normalizedTitle) {
		String decomposed = Normalizer.normalize(normalizedTitle, Normalizer.Form.NFKD);
		String strippedMarks = COMBINING_MARKS.matcher(decomposed).replaceAll("");
		String lower = strippedMarks.toLowerCase(Locale.ROOT);
		String asciiAlnum = NON_ASCII_ALNUM.matcher(lower).replaceAll("");
		if (!asciiAlnum.isEmpty()) {
			return asciiAlnum;
		}
		return NON_UNICODE_ALNUM.matcher(lower).replaceAll("");
	}

	static PrecisionLevel classifyPrecision(GeoEvent event) {
		String location = normalizeWhitespace(event.locationName());
		Integer geoType = event.geoType();
		if (geoType != null) {
			return switch (geoType) {
				case 1 -> PrecisionLevel.COUNTRY;
				case 2, 5 -> PrecisionLevel.REGION;
				case 3, 4 -> isSiteLocation(location) ? PrecisionLevel.SITE : PrecisionLevel.CITY;
				default -> inferPrecisionFromLocation(location);
			};
		}
		return inferPrecisionFromLocation(location);
	}

	private static PrecisionLevel inferPrecisionFromLocation(String location) {
		if (location == null) {
			return PrecisionLevel.UNKNOWN;
		}
		if (isSiteLocation(location)) {
			return PrecisionLevel.SITE;
		}
		String[] rawParts = location.split(",");
		int nonBlankParts = 0;
		String firstPart = null;
		for (String part : rawParts) {
			String trimmed = part.strip();
			if (!trimmed.isEmpty()) {
				if (firstPart == null) {
					firstPart = trimmed;
				}
				nonBlankParts++;
			}
		}
		if (nonBlankParts >= 3) {
			return PrecisionLevel.CITY;
		}
		if (nonBlankParts == 2) {
			return REGION_LOCATION_PATTERN.matcher(firstPart).find()
					? PrecisionLevel.REGION
					: PrecisionLevel.CITY;
		}
		return nonBlankParts == 1 ? PrecisionLevel.COUNTRY : PrecisionLevel.UNKNOWN;
	}

	private static boolean isSiteLocation(String location) {
		return location != null && SITE_LOCATION_PATTERN.matcher(location).find();
	}

	static double calculateConfidence(GeoEvent event, String normalizedTitle, PrecisionLevel precision) {
		double score = scoreCoordinatePrecision(event.latitude(), event.longitude(), precision)
				+ scoreCanonicalSourceUrl(event.sourceUrl())
				+ scoreTitleSubstance(normalizedTitle)
				+ scoreNamedEntities(event, normalizedTitle, precision);
		double clamped = Math.max(0.0, Math.min(1.0, score));
		return Math.round(clamped * 100.0) / 100.0;
	}

	private static double scoreCoordinatePrecision(double lat, double lon, PrecisionLevel precision) {
		double base = switch (precision) {
			case SITE -> 0.42;
			case CITY -> 0.36;
			case REGION -> 0.24;
			case COUNTRY -> 0.04;
			case UNKNOWN -> 0.00;
		};
		if (precision == PrecisionLevel.COUNTRY || precision == PrecisionLevel.UNKNOWN) {
			// Centroid coordinates carry many decimal digits without sub-national precision.
			return base;
		}
		int minDecimals = Math.min(decimalPlaces(lat), decimalPlaces(lon));
		double decimalBonus = switch (minDecimals) {
			case 0 -> 0.00;
			case 1 -> 0.02;
			case 2 -> 0.04;
			default -> 0.06;
		};
		return base + decimalBonus;
	}

	private static int decimalPlaces(double value) {
		BigDecimal normalized = BigDecimal.valueOf(value).stripTrailingZeros();
		return Math.max(0, normalized.scale());
	}

	private static double scoreCanonicalSourceUrl(String sourceUrl) {
		if (sourceUrl == null || sourceUrl.isBlank()) {
			return 0.00;
		}
		try {
			URI uri = new URI(sourceUrl.strip());
			String scheme = uri.getScheme();
			String host = uri.getHost();
			if (scheme == null || host == null) {
				return 0.00;
			}
			String lowerScheme = scheme.toLowerCase(Locale.ROOT);
			if (!lowerScheme.equals("https") && !lowerScheme.equals("http")) {
				return 0.00;
			}
			String lowerHost = host.toLowerCase(Locale.ROOT);
			if (!lowerHost.contains(".") || lowerHost.equals("localhost") || lowerHost.endsWith(".local")) {
				return 0.00;
			}
			String path = uri.getPath();
			boolean hasArticlePath = path != null && path.strip().length() > 1;
			if (lowerScheme.equals("https") && hasArticlePath) {
				return 0.18;
			}
			if (hasArticlePath || lowerScheme.equals("https")) {
				return 0.12;
			}
			return 0.08;
		}
		catch (URISyntaxException _) {
			return 0.00;
		}
	}

	private static double scoreTitleSubstance(String normalizedTitle) {
		int length = normalizedTitle.length();
		int substantiveWords = 0;
		Matcher matcher = WORD_TOKENS.matcher(normalizedTitle);
		while (matcher.find()) {
			if (HAS_TWO_LETTERS.matcher(matcher.group()).matches()) {
				substantiveWords++;
			}
		}
		if (length >= 45 && substantiveWords >= 6) {
			return 0.17;
		}
		if (length >= 32 && substantiveWords >= 4) {
			return 0.14;
		}
		if (length >= 24 && substantiveWords >= 3) {
			return 0.10;
		}
		if (substantiveWords >= 2) {
			return 0.07;
		}
		return 0.02;
	}

	private static double scoreNamedEntities(GeoEvent event, String normalizedTitle, PrecisionLevel precision) {
		double score = 0.0;
		score += scoreActor(event.actor1Name(), 0.06, 0.02);
		score += scoreActor(event.actor2Name(), 0.05, 0.02);

		if (event.locationName() != null && !event.locationName().isBlank()) {
			score += switch (precision) {
				case SITE, CITY, REGION -> 0.04;
				case COUNTRY, UNKNOWN -> 0.00;
			};
		}

		Set<String> existingActorTokens = extractTokens(event.actor1Name(), event.actor2Name());
		int titleEntities = countTitleNamedEntities(normalizedTitle, existingActorTokens);
		score += Math.min(0.06, titleEntities * 0.02);
		double cap = (precision == PrecisionLevel.COUNTRY || precision == PrecisionLevel.UNKNOWN) ? 0.15 : 0.17;
		return Math.min(cap, score);
	}

	private static double scoreActor(String actor, double specificScore, double genericScore) {
		if (actor == null || actor.isBlank()) {
			return 0.0;
		}
		String upper = normalizeWhitespace(actor).toUpperCase(Locale.ROOT);
		return GENERIC_ACTORS.contains(upper) ? genericScore : specificScore;
	}

	private static Set<String> extractTokens(String... values) {
		Set<String> tokens = new HashSet<>();
		for (String value : values) {
			if (value == null || value.isBlank()) {
				continue;
			}
			Matcher matcher = WORD_TOKENS.matcher(value);
			while (matcher.find()) {
				tokens.add(matcher.group().toUpperCase(Locale.ROOT));
			}
		}
		return tokens;
	}

	private static int countTitleNamedEntities(String normalizedTitle, Set<String> excludedTokens) {
		Set<String> entities = new HashSet<>();
		Matcher matcher = WORD_TOKENS.matcher(normalizedTitle);
		int tokenIndex = 0;
		while (matcher.find()) {
			String token = matcher.group();
			String upper = token.toUpperCase(Locale.ROOT);
			boolean isAllCapsAcronym = token.length() >= 2 && token.equals(upper) && HAS_TWO_LETTERS.matcher(token).matches();
			boolean isTitleCaseWord = token.length() >= 3
					&& Character.isUpperCase(token.charAt(0))
					&& Character.isLowerCase(token.charAt(1));
			if (!TITLE_ENTITY_STOPWORDS.contains(upper)
					&& !GENERIC_ACTORS.contains(upper)
					&& !excludedTokens.contains(upper)) {
				if (isAllCapsAcronym || (isTitleCaseWord && tokenIndex > 0)) {
					entities.add(upper);
				}
			}
			tokenIndex++;
		}
		return entities.size();
	}

	private static Optional<String> findNoiseMatch(String normalizedTitle, String sourceUrl) {
		Matcher titleMatcher = TITLE_NOISE_PATTERN.matcher(normalizedTitle);
		if (titleMatcher.find()) {
			return Optional.of(titleMatcher.group().toLowerCase(Locale.ROOT));
		}
		if (sourceUrl != null && !sourceUrl.isBlank()) {
			try {
				URI uri = new URI(sourceUrl.strip());
				String path = uri.getPath();
				if (path != null && !path.isBlank()) {
					Matcher urlMatcher = URL_PATH_NOISE_PATTERN.matcher(path);
					if (urlMatcher.find()) {
						return Optional.of("url:" + urlMatcher.group().toLowerCase(Locale.ROOT));
					}
				}
			}
			catch (URISyntaxException _) {
				// Invalid URL syntax is handled in confidence scoring rather than noise matching.
			}
		}
		return Optional.empty();
	}

	static Optional<ParsedTimestamp> parseTimestampToUtc(String rawTimestamp) {
		if (rawTimestamp == null || rawTimestamp.isBlank()) {
			return Optional.empty();
		}
		String trimmed = rawTimestamp.strip();

		// 1. ISO-8601 with explicit offset (e.g. 2026-12-16T17:00:00Z or 2026-12-16T19:00:00+02:00)
		try {
			OffsetDateTime odt = OffsetDateTime.parse(trimmed);
			boolean nonUtc = !ZoneOffset.UTC.equals(odt.getOffset());
			return Optional.of(new ParsedTimestamp(odt.toInstant(), odt.toLocalDate(), nonUtc));
		}
		catch (DateTimeParseException _) {
		}

		// 2. ISO-8601 ZonedDateTime (e.g. 2026-12-16T19:00:00+02:00[Europe/Kiev])
		try {
			ZonedDateTime zdt = ZonedDateTime.parse(trimmed);
			boolean nonUtc = !ZoneOffset.UTC.equals(zdt.getOffset());
			return Optional.of(new ParsedTimestamp(zdt.toInstant(), zdt.toLocalDate(), nonUtc));
		}
		catch (DateTimeParseException _) {
		}

		// 3. RFC-1123 date-time (RSS/HTTP headers)
		try {
			ZonedDateTime zdt = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
			boolean nonUtc = !ZoneOffset.UTC.equals(zdt.getOffset());
			return Optional.of(new ParsedTimestamp(zdt.toInstant(), zdt.toLocalDate(), nonUtc));
		}
		catch (DateTimeParseException _) {
		}

		// 4. GDELT 14-digit UTC timestamp (yyyyMMddHHmmss)
		try {
			LocalDateTime ldt = LocalDateTime.parse(trimmed, GDELT_TIMESTAMP);
			return Optional.of(new ParsedTimestamp(ldt.toInstant(ZoneOffset.UTC), ldt.toLocalDate(), false));
		}
		catch (DateTimeParseException _) {
		}

		// 5. Strict local ISO date-time (assumed UTC)
		for (DateTimeFormatter formatter : new DateTimeFormatter[] {
				ISO_LOCAL_DATETIME_STRICT, SPACE_LOCAL_DATETIME }) {
			try {
				LocalDateTime ldt = LocalDateTime.parse(trimmed, formatter);
				return Optional.of(new ParsedTimestamp(ldt.toInstant(ZoneOffset.UTC), ldt.toLocalDate(), false));
			}
			catch (DateTimeParseException _) {
			}
		}

		// 6. Strict date-only (yyyy-MM-dd or GDELT SQLDATE yyyyMMdd, start of day UTC)
		for (DateTimeFormatter formatter : new DateTimeFormatter[] { ISO_LOCAL_DATE_STRICT, GDELT_DATE }) {
			try {
				LocalDate ld = LocalDate.parse(trimmed, formatter);
				return Optional.of(new ParsedTimestamp(ld.atStartOfDay(ZoneOffset.UTC).toInstant(), ld, false));
			}
			catch (DateTimeParseException _) {
			}
		}

		return Optional.empty();
	}

	private static LocalDate resolveUtcEventDate(LocalDate eventDate, ParsedTimestamp parsed) {
		LocalDate utcDateFromTimestamp = LocalDate.ofInstant(parsed.utcInstant(), ZoneOffset.UTC);
		if (eventDate == null) {
			return utcDateFromTimestamp;
		}
		if (parsed.hasExplicitNonUtcOffset() && eventDate.equals(parsed.sourceLocalDate())) {
			return utcDateFromTimestamp;
		}
		return eventDate;
	}

	private static ValidationResult.Rejected reject(
			GeoEvent event,
			RejectReason reason,
			String detail,
			String normalizedTitle,
			Instant parsedTimestampUtc,
			PrecisionLevel precisionLevel,
			Double confidenceScore) {
		String source = event.source() == null || event.source().isBlank()
				? "UNKNOWN"
				: JsonPayloadSerializer.sanitizeTextForPostgres(event.source().strip());
		if (source.length() > 64) {
			source = source.substring(0, 64);
		}
		String rawTitle = JsonPayloadSerializer.sanitizeTextForPostgres(event.title());
		String sourceUrl = JsonPayloadSerializer.sanitizeTextForPostgres(event.sourceUrl());
		if (sourceUrl != null && sourceUrl.length() > 2048) {
			sourceUrl = sourceUrl.substring(0, 2048);
		}
		String rawPayloadJson = JsonPayloadSerializer.serializeQuarantinePayload(
				event, reason, detail, normalizedTitle, parsedTimestampUtc, precisionLevel, confidenceScore);
		return new ValidationResult.Rejected(new QuarantinedGeoEvent(
				source, rawTitle, sourceUrl, reason, rawPayloadJson));
	}

	record ParsedTimestamp(Instant utcInstant, LocalDate sourceLocalDate, boolean hasExplicitNonUtcOffset) {
	}
}
