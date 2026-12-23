package io.roadstream.aggregator.stream;

import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 메시지 값을 JSON 으로 읽고 쓴다. */
final class JsonSerde {

	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES) // 빠진 숫자를 0 으로 채우지 않는다
			.build();

	private JsonSerde() {
	}

	static <T> Serde<T> of(Class<T> type) {
		return Serdes.serdeFrom(
				(topic, value) -> value == null ? null : JSON.writeValueAsBytes(value),
				(topic, bytes) -> {
					try {
						return bytes == null ? null : JSON.readValue(bytes, type);
					} catch (JacksonException e) {
						throw new SerializationException(topic + " 의 메시지를 읽지 못했다", e); // 처리기가 기록하고 건너뛴다
					}
				});
	}
}
