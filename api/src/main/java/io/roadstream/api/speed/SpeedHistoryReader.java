package io.roadstream.api.speed;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import io.roadstream.api.link.RoadType;
import io.roadstream.api.speed.SpeedHistory.WindowSpeed;

/** PostgreSQL 의 link_speed_5m 표에서 링크 하나의 이력을 읽는다. */
@Component
class SpeedHistoryReader {

	private static final String SELECT = """
			SELECT window_start, speed_kmh, vehicle_count, point_count FROM link_speed_5m
			WHERE link_id = ? AND window_start >= ? AND window_start < ?
			ORDER BY window_start
			""";

	private final JdbcTemplate jdbc;

	SpeedHistoryReader(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 시작 시각이 from 이상 to 미만인 구간. */
	List<WindowSpeed> read(String linkId, RoadType road, Instant from, Instant to) {
		return jdbc.query(SELECT, (row, n) -> new WindowSpeed(SpeedWindow.inSeoul(row.getTimestamp("window_start").toInstant()),
				row.getDouble("speed_kmh"), CongestionLevel.of(road, row.getDouble("speed_kmh")), row.getInt("vehicle_count"),
				row.getInt("point_count")), linkId, Timestamp.from(from), Timestamp.from(to));
	}
}
