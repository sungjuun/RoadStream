package io.roadstream.matcher.stream;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.roadstream.matcher.hmm.MatchedPoint;

/**
 * gps.matched.v1 의 메시지 값: 링크가 확정된 점.
 *
 * @param eventTsMs   측정 시각. 레코드 타임스탬프와 같다
 * @param linkId      링크 ID. PostGIS road_link.link_id 와 같다
 * @param offsetM     링크 시작점에서 진행 방향으로 잰 거리(m)
 * @param distanceM   GPS 점과 링크 사이 거리(m). 크면 매칭을 의심할 근거가 된다
 * @param late        늦게 도착해, 이미 확정된 경로에 시각으로 붙인 점. 같은 차량의 앞선 메시지보다 측정 시각이 이르다
 * @param matchedTsMs 확정한 시각. 측정 시각과의 차이가 맵매칭까지의 지연이다
 */
public record MatchedGps(
		@JsonProperty("schema_version") int schemaVersion,
		@JsonProperty("vehicle_id") String vehicleId,
		@JsonProperty("event_ts_ms") long eventTsMs,
		@JsonProperty("link_id") String linkId,
		@JsonProperty("offset_m") double offsetM,
		@JsonProperty("distance_m") double distanceM,
		@JsonProperty("speed_kmh") double speedKmh,
		@JsonProperty("late") boolean late,
		@JsonProperty("matched_ts_ms") long matchedTsMs) {

	static final int SCHEMA_VERSION = 1;

	/** @param matchedTsMs 확정한 시각 */
	public static MatchedGps of(String vehicleId, String linkId, MatchedPoint point, long matchedTsMs) {
		return new MatchedGps(SCHEMA_VERSION, vehicleId, point.tsMs(), linkId, roundToDecimeter(point.offset()),
				roundToDecimeter(point.distance()), point.speedKmh(), point.late(), matchedTsMs);
	}

	/** GPS 오차가 수 m 라서 그보다 작은 자리는 의미가 없다. */
	private static double roundToDecimeter(double meters) {
		return Math.round(meters * 10) / 10.0;
	}
}
