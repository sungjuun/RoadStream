package io.roadstream.collector.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 검증·정규화된 GPS 레코드. Kafka 토픽 gps.raw.v1 의 메시지 값.
 *
 * <p>측정 시각은 epoch 밀리초로 바꿔 둔다. 같은 값이 Kafka 레코드 타임스탬프로도 쓰인다(이벤트 시각).
 * 수신 시각을 함께 남겨 도착 지연 분포를 잴 수 있게 한다.
 */
public record GpsEvent(
		@JsonProperty("schema_version") int schemaVersion,
		@JsonProperty("vehicle_id") String vehicleId,
		@JsonProperty("event_ts_ms") long eventTsMs,
		@JsonProperty("received_ts_ms") long receivedTsMs,
		@JsonProperty("lat") double lat,
		@JsonProperty("lon") double lon,
		@JsonProperty("speed_kmh") double speedKmh,
		@JsonProperty("heading_deg") double headingDeg) {

	public static final int SCHEMA_VERSION = 1;

	public long arrivalDelayMs() {
		return receivedTsMs - eventTsMs;
	}
}
