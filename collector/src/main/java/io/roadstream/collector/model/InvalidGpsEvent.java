package io.roadstream.collector.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 거부된 레코드. Kafka 토픽 gps.invalid.v1(DLQ) 의 메시지 값.
 * 원본을 그대로 남겨 나중에 단말·통신 문제를 분석할 수 있게 한다.
 */
public record InvalidGpsEvent(
		@JsonProperty("schema_version") int schemaVersion,
		@JsonProperty("received_ts_ms") long receivedTsMs,
		@JsonProperty("reason") String reason,
		@JsonProperty("field") String field,
		@JsonProperty("detail") String detail,
		@JsonProperty("raw") Object raw) {

	/** 원본에 vehicle_id 문자열이 있으면 메시지 키로 쓴다(같은 차량의 불량 데이터를 모아 보기 위해). */
	public String keyOrNull() {
		if (raw instanceof java.util.Map<?, ?> map && map.get("vehicle_id") instanceof String s && !s.isBlank()) {
			return s;
		}
		return null;
	}
}
