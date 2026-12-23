package io.roadstream.matcher.stream;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.roadstream.matcher.hmm.GpsPoint;

/** gps.raw.v1 의 메시지 값 중 맵매칭이 쓰는 필드 (ADR 0009). 나머지 필드는 무시한다. */
@JsonIgnoreProperties(ignoreUnknown = true)
record RawGps(
		@JsonProperty("event_ts_ms") long eventTsMs,
		@JsonProperty("lat") double lat,
		@JsonProperty("lon") double lon,
		@JsonProperty("speed_kmh") double speedKmh,
		@JsonProperty("heading_deg") double headingDeg) {

	GpsPoint toPoint() {
		return new GpsPoint(eventTsMs, lon, lat, speedKmh, headingDeg);
	}
}
