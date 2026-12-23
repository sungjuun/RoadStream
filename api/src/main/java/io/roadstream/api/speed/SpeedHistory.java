package io.roadstream.api.speed;

import java.time.OffsetDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 링크 하나의 기간 이력. 시각 순서이고, 지나간 차가 없던 구간은 빠져 있다. */
record SpeedHistory(@JsonProperty("link_id") String linkId, List<WindowSpeed> speeds) {

	record WindowSpeed(
			@JsonProperty("window_start") OffsetDateTime windowStart,
			@JsonProperty("speed_kmh") double speedKmh,
			CongestionLevel level,
			@JsonProperty("vehicle_count") int vehicleCount,
			@JsonProperty("point_count") int pointCount) {
	}
}
