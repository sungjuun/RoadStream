package io.roadstream.aggregator.stream;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** gps.matched.v1 의 메시지 값 중 집계가 쓰는 필드 (ADR 0017). 측정 시각은 레코드 타임스탬프로 받는다. */
@JsonIgnoreProperties(ignoreUnknown = true)
record MatchedGps(
		@JsonProperty("vehicle_id") String vehicleId,
		@JsonProperty("link_id") String linkId,
		@JsonProperty("speed_kmh") double speedKmh) {
}
