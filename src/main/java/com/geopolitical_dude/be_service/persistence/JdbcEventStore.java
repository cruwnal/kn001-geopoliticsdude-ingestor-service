package com.geopolitical_dude.be_service.persistence;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;

import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.geopolitical_dude.be_service.domain.GeoEvent;
import com.geopolitical_dude.be_service.domain.ValidatedGeoEvent;
import com.geopolitical_dude.be_service.ingestion.EventStore;

@Repository
class JdbcEventStore implements EventStore {

	static final int BATCH_SIZE = 500;

	/**
	 * Uses {@code ON CONFLICT DO NOTHING} so re-polls and cross-export duplicates safely ignore
	 * conflicts on both {@code geo_events_pkey (id)} and the unique partial index
	 * {@code uq_geo_events_event_hash (event_hash) WHERE event_hash IS NOT NULL}.
	 */
	static final String INSERT_SQL = """
			INSERT INTO public.geo_events (
			    id, event_date, event_code, country_code, region_code, severity, actor1_name, actor2_name,
			    goldstein_scale, num_sources, avg_tone, latitude, longitude, location_name, source_url,
			    event_hash, precision_level, confidence_score)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT DO NOTHING
			""";

	private final JdbcTemplate jdbc;

	JdbcEventStore(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public int saveAll(List<ValidatedGeoEvent> events) {
		if (events.isEmpty()) {
			return 0;
		}
		int inserted = 0;
		for (int from = 0; from < events.size(); from += BATCH_SIZE) {
			List<ValidatedGeoEvent> chunk = events.subList(from, Math.min(from + BATCH_SIZE, events.size()));
			int[] counts = jdbc.batchUpdate(INSERT_SQL, new BatchPreparedStatementSetter() {
				@Override
				public void setValues(PreparedStatement ps, int i) throws SQLException {
					bind(ps, chunk.get(i));
				}

				@Override
				public int getBatchSize() {
					return chunk.size();
				}
			});
			inserted += countInserted(counts);
		}
		return inserted;
	}

	static int countInserted(int[] batchCounts) {
		int inserted = 0;
		for (int updateCount : batchCounts) {
			if (updateCount > 0) {
				inserted += updateCount;
			}
			else if (updateCount == Statement.SUCCESS_NO_INFO) {
				inserted++;
			}
		}
		return inserted;
	}

	private static void bind(PreparedStatement ps, ValidatedGeoEvent validated) throws SQLException {
		GeoEvent e = validated.event();
		ps.setLong(1, e.id());
		ps.setDate(2, Date.valueOf(validated.utcEventDate()));
		ps.setString(3, e.eventCode());
		ps.setString(4, e.countryCode());
		ps.setString(5, e.region().code());
		ps.setString(6, e.severity().name());
		ps.setString(7, e.actor1Name());
		ps.setString(8, e.actor2Name());
		ps.setObject(9, e.goldsteinScale(), Types.DOUBLE);
		ps.setObject(10, e.numSources(), Types.INTEGER);
		ps.setObject(11, e.avgTone(), Types.DOUBLE);
		ps.setObject(12, e.latitude(), Types.DOUBLE);
		ps.setObject(13, e.longitude(), Types.DOUBLE);
		ps.setString(14, e.locationName());
		ps.setString(15, e.sourceUrl());
		ps.setString(16, validated.eventHash());
		ps.setString(17, validated.precisionLevel().name());
		ps.setDouble(18, validated.confidenceScore());
	}
}
