package com.geopolitical_dude.be_service.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Statement;

import org.junit.jupiter.api.Test;

class JdbcEventStoreTests {

	@Test
	void countsInsertedRowsAndExcludesConflictSkippedZeroes() {
		int[] batchCounts = { 1, 0, 1, Statement.SUCCESS_NO_INFO, 0, 1, Statement.EXECUTE_FAILED };

		assertThat(JdbcEventStore.countInserted(batchCounts)).isEqualTo(4);
	}

	@Test
	void insertSqlIncludesValidationColumnsAndConflictSafeClause() {
		assertThat(JdbcEventStore.INSERT_SQL)
				.contains("event_hash")
				.contains("precision_level")
				.contains("confidence_score")
				.contains("ON CONFLICT DO NOTHING");
	}
}
