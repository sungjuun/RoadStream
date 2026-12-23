package io.roadstream.api.speed;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 가장 최근에 공개된 5분 구간의 모든 링크.
 *
 * @param windowStart 구간이 시작한 시각. 최근 1시간 안에 공개된 값이 없으면 null
 * @param windowEnd   구간이 끝난 시각. 이 값이 지금보다 한참 전이면 집계가 멈춘 것이다
 * @param links       값이 있는 링크만 담는다. 여기 없는 링크는 지나간 차가 없어 "정보 없음"이다
 */
record LatestSpeeds(
		@JsonProperty("window_start") OffsetDateTime windowStart,
		@JsonProperty("window_end") OffsetDateTime windowEnd,
		List<LinkSpeed> links) {

	/** 내줄 구간이 없다. */
	static final LatestSpeeds NONE = new LatestSpeeds(null, null, List.of());

	boolean startsAfter(Instant time) {
		return windowStart != null && windowStart.toInstant().isAfter(time);
	}

	/** @param vehicleCount 값을 낸 차량 수. 1~2대면 실제와 많이 다를 수 있다 */
	record LinkSpeed(
			@JsonProperty("link_id") String linkId,
			@JsonProperty("speed_kmh") double speedKmh,
			CongestionLevel level,
			@JsonProperty("vehicle_count") int vehicleCount,
			@JsonProperty("point_count") int pointCount) {
	}
}
