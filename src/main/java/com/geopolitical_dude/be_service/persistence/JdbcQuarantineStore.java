package com.geopolitical_dude.be_service.persistence;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.geopolitical_dude.be_service.domain.QuarantinedGeoEvent;
import com.geopolitical_dude.be_service.ingestion.QuarantineStore;

@Repository
class JdbcQuarantineStore implements QuarantineStore {

	static final int BATCH_SIZE = 500;

	static final String INSERT_SQL = """
			INSERT INTO public.geo_events_quarantine (source, raw_title, source_url, reject_reason, raw_payload)
			VALUES (?, ?, ?, ?, CAST(? AS jsonb))
			""";

	private final JdbcTemplate jdbc;

	JdbcQuarantineStore(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public void saveAll(List<QuarantinedGeoEvent> quarantinedEvents) {
		if (quarantinedEvents.isEmpty()) {
			return;
		}
		for (int from = 0; from < quarantinedEvents.size(); from += BATCH_SIZE) {
			List<QuarantinedGeoEvent> chunk =
					quarantinedEvents.subList(from, Math.min(from + BATCH_SIZE, quarantinedEvents.size()));
			jdbc.batchUpdate(INSERT_SQL, new BatchPreparedStatementSetter() {
				@Override
				public void setValues(PreparedStatement ps, int i) throws SQLException {
					bind(ps, chunk.get(i));
				}

				@Override
				public int getBatchSize() {
					return chunk.size();
				}
			});
		}
	}

	private static void bind(PreparedStatement ps, QuarantinedGeoEvent q) throws SQLException {
		ps.setString(1, q.source());
		ps.setString(2, q.rawTitle());
		ps.setString(3, q.sourceUrl());
		ps.setString(4, q.rejectReason().name());
		ps.setString(5, q.rawPayloadJson());
	}
}
