package io.roadstream.aggregator.store;

import java.sql.Timestamp;
import java.util.List;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import io.roadstream.aggregator.stream.LinkSpeed;

/** 대표속도 이력 (PostgreSQL 의 link_speed_5m 표). 달마다 나뉜 표를 챙기는 일은 {@link HistoryMonths} 가 한다. */
@Component
public class SpeedHistoryStore {

	/**
	 * 같은 링크와 구간이 이미 있으면 덮어쓴다. 같은 메시지를 두 번 써도 결과가 같다.
	 * 점 수가 더 적은 값으로는 덮어쓰지 않는다. 토픽을 처음부터 다시 읽을 때, 늦은 점까지 더해 완성된 값이
	 * 고치기 전의 값으로 잠시라도 되돌아가지 않게 하기 위해서다.
	 */
	private static final String UPSERT = """
			INSERT INTO link_speed_5m AS old (link_id, window_start, speed_kmh, vehicle_count, point_count)
			VALUES (?, ?, ?, ?, ?)
			ON CONFLICT (link_id, window_start) DO UPDATE
			SET speed_kmh = excluded.speed_kmh, vehicle_count = excluded.vehicle_count, point_count = excluded.point_count,
			    updated_at = now()
			WHERE excluded.point_count >= old.point_count
			""";

	private final JdbcTemplate jdbc;
	private final HistoryMonths months;

	SpeedHistoryStore(JdbcTemplate jdbc, HistoryMonths months) {
		this.jdbc = jdbc;
		this.months = months;
	}

	public void write(List<LinkSpeed> speeds) {
		List<LinkSpeed> writable = months.writable(speeds);
		try {
			jdbc.batchUpdate(UPSERT, writable.stream().map(speed -> new Object[] {
					speed.linkId(), new Timestamp(speed.windowStartMs()), speed.speedKmh(), speed.vehicleCount(), speed.pointCount()
			}).toList());
		} catch (DataAccessException e) {
			months.forget();
			throw e;
		}
	}
}
