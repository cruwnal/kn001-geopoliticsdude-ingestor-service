package com.geopolitical_dude.be_service.validation;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import com.geopolitical_dude.be_service.domain.GeoEvent;
import com.geopolitical_dude.be_service.domain.PrecisionLevel;
import com.geopolitical_dude.be_service.domain.RejectReason;

/**
 * Dependency-free, RFC 8259-compliant JSON serializer for {@code geo_events_quarantine.raw_payload} JSONB.
 * Strips NUL bytes and encodes non-finite doubles as strings so PostgreSQL {@code JSONB} always accepts the payload.
 */
final class JsonPayloadSerializer {

	private JsonPayloadSerializer() {
	}

	static String serializeQuarantinePayload(
			GeoEvent event,
			RejectReason reason,
			String detail,
			String normalizedTitle,
			Instant parsedTimestampUtc,
			PrecisionLevel precisionLevel,
			Double confidenceScore) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("eventId", event.id());
		payload.put("source", event.source());
		payload.put("eventDate", event.eventDate() == null ? null : event.eventDate().toString());
		payload.put("rawTimestamp", event.rawTimestamp());
		payload.put("parsedTimestampUtc", parsedTimestampUtc == null ? null : parsedTimestampUtc.toString());
		payload.put("eventCode", event.eventCode());
		payload.put("countryCode", event.countryCode());
		payload.put("region", event.region() == null ? null : event.region().code());
		payload.put("severity", event.severity() == null ? null : event.severity().name());
		payload.put("actor1Name", event.actor1Name());
		payload.put("actor2Name", event.actor2Name());
		payload.put("goldsteinScale", event.goldsteinScale());
		payload.put("numSources", event.numSources());
		payload.put("avgTone", event.avgTone());
		payload.put("latitude", event.latitude());
		payload.put("longitude", event.longitude());
		payload.put("geoType", event.geoType());
		payload.put("locationName", event.locationName());
		payload.put("sourceUrl", event.sourceUrl());
		payload.put("rawTitle", event.title());
		payload.put("normalizedTitle", normalizedTitle);
		payload.put("rejectReason", reason.name());
		payload.put("rejectDetail", detail);
		if (precisionLevel != null) {
			payload.put("precisionLevel", precisionLevel.name());
		}
		if (confidenceScore != null) {
			payload.put("confidenceScore", confidenceScore);
		}
		return toJsonObject(payload);
	}

	static String sanitizeTextForPostgres(String value) {
		if (value == null) {
			return null;
		}
		return value.indexOf('\0') >= 0 ? value.replace("\0", "") : value;
	}

	private static String toJsonObject(Map<String, Object> fields) {
		var sb = new StringBuilder(256);
		sb.append('{');
		boolean first = true;
		for (var entry : fields.entrySet()) {
			if (!first) {
				sb.append(',');
			}
			first = false;
			appendString(sb, entry.getKey());
			sb.append(':');
			appendValue(sb, entry.getValue());
		}
		sb.append('}');
		return sb.toString();
	}

	private static void appendValue(StringBuilder sb, Object value) {
		switch (value) {
			case null -> sb.append("null");
			case String s -> appendString(sb, s);
			case Boolean b -> sb.append(b ? "true" : "false");
			case Double d -> {
				if (Double.isFinite(d)) {
					sb.append(d);
				}
				else {
					appendString(sb, d.toString());
				}
			}
			case Float f -> {
				if (Float.isFinite(f)) {
					sb.append(f);
				}
				else {
					appendString(sb, f.toString());
				}
			}
			case Number n -> sb.append(n);
			default -> appendString(sb, value.toString());
		}
	}

	private static void appendString(StringBuilder sb, String raw) {
		sb.append('"');
		for (int i = 0; i < raw.length(); i++) {
			char ch = raw.charAt(i);
			switch (ch) {
				case '\0' -> {
					// PostgreSQL JSONB rejects \u0000; strip NUL bytes.
				}
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\b' -> sb.append("\\b");
				case '\f' -> sb.append("\\f");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> {
					if (ch < 0x20) {
						sb.append(String.format("\\u%04x", (int) ch));
					}
					else {
						sb.append(ch);
					}
				}
			}
		}
		sb.append('"');
	}
}
