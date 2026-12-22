package io.roadstream.collector.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.roadstream.collector.config.CollectorProperties;
import io.roadstream.collector.model.GpsEvent;
import io.roadstream.collector.validation.ValidationResult.Invalid;
import io.roadstream.collector.validation.ValidationResult.Valid;

class GpsValidatorTest {

	/** 수신 시각: 2026-12-17T07:00:10+09:00 */
	static final long RECEIVED = OffsetDateTime.parse("2026-12-17T07:00:10+09:00").toInstant().toEpochMilli();

	static CollectorProperties props() {
		return new CollectorProperties("", 1000,
				new CollectorProperties.ServiceArea(37.40, 37.75, 126.70, 127.30),
				Duration.ofSeconds(60), Duration.ofHours(1), Duration.ofSeconds(10),
				new CollectorProperties.Topics("gps.raw.v1", "gps.invalid.v1", 6, (short) 1, Duration.ofDays(3)));
	}

	final GpsValidator validator = new GpsValidator(props());

	static Map<String, Object> record() {
		Map<String, Object> r = new HashMap<>();
		r.put("vehicle_id", "V0001");
		r.put("ts", "2026-12-17T07:00:01.000+09:00");
		r.put("lat", 37.557441);
		r.put("lon", 126.930054);
		r.put("speed_kmh", 63.6);
		r.put("heading_deg", 115.3);
		return r;
	}

	static Map<String, Object> with(String key, Object value) {
		Map<String, Object> r = record();
		r.put(key, value);
		return r;
	}

	static Map<String, Object> without(String key) {
		Map<String, Object> r = record();
		r.remove(key);
		return r;
	}

	@Test
	void validRecordIsNormalized() {
		ValidationResult result = validator.validate(record(), RECEIVED);

		assertThat(result).isInstanceOf(Valid.class);
		GpsEvent e = ((Valid) result).event();
		assertThat(e.schemaVersion()).isEqualTo(1);
		assertThat(e.vehicleId()).isEqualTo("V0001");
		assertThat(e.eventTsMs()).isEqualTo(RECEIVED - 9_000); // 07:00:01 → 9초 전
		assertThat(e.receivedTsMs()).isEqualTo(RECEIVED);
		assertThat(e.arrivalDelayMs()).isEqualTo(9_000);
		assertThat(e.lat()).isEqualTo(37.557441);
		assertThat(e.speedKmh()).isEqualTo(63.6);
	}

	@Test
	void integerNumbersAndUtcTimestampAreAccepted() {
		Map<String, Object> r = record();
		r.put("speed_kmh", 0); // JSON 정수
		r.put("heading_deg", 360); // 360 → 0 으로 정규화
		r.put("ts", "2026-12-16T22:00:01Z"); // UTC 표기도 시간대가 있으므로 허용
		ValidationResult result = validator.validate(r, RECEIVED);

		assertThat(result).isInstanceOf(Valid.class);
		GpsEvent e = ((Valid) result).event();
		assertThat(e.headingDeg()).isEqualTo(0.0);
		assertThat(e.eventTsMs()).isEqualTo(RECEIVED - 9_000);
	}

	@Test
	void extraFieldsAreIgnored() {
		assertThat(validator.validate(with("battery", 87), RECEIVED)).isInstanceOf(Valid.class);
	}

	static Stream<Arguments> invalidRecords() {
		return Stream.of(
				Arguments.of("배열 원소가 객체가 아님", "V0001", RejectReason.NOT_AN_OBJECT, null),
				Arguments.of("목록", List.of(1, 2), RejectReason.NOT_AN_OBJECT, null),
				Arguments.of("vehicle_id 누락", without("vehicle_id"), RejectReason.MISSING_FIELD, "vehicle_id"),
				Arguments.of("ts 누락", without("ts"), RejectReason.MISSING_FIELD, "ts"),
				Arguments.of("lat null", with("lat", null), RejectReason.MISSING_FIELD, "lat"),
				Arguments.of("heading 누락", without("heading_deg"), RejectReason.MISSING_FIELD, "heading_deg"),
				Arguments.of("vehicle_id 숫자", with("vehicle_id", 1), RejectReason.INVALID_TYPE, "vehicle_id"),
				Arguments.of("ts 숫자(epoch)", with("ts", 1797462001000L), RejectReason.INVALID_TYPE, "ts"),
				Arguments.of("lat 문자열", with("lat", "37.5"), RejectReason.INVALID_TYPE, "lat"),
				Arguments.of("speed 불리언", with("speed_kmh", true), RejectReason.INVALID_TYPE, "speed_kmh"),
				Arguments.of("vehicle_id 빈 문자열", with("vehicle_id", ""), RejectReason.INVALID_VEHICLE_ID, "vehicle_id"),
				Arguments.of("vehicle_id 공백 포함", with("vehicle_id", "V 01"), RejectReason.INVALID_VEHICLE_ID, "vehicle_id"),
				Arguments.of("vehicle_id 65자", with("vehicle_id", "V".repeat(65)), RejectReason.INVALID_VEHICLE_ID, "vehicle_id"),
				Arguments.of("위도 범위 밖", with("lat", 91.0), RejectReason.LAT_OUT_OF_RANGE, "lat"),
				Arguments.of("경도 범위 밖", with("lon", -180.5), RejectReason.LON_OUT_OF_RANGE, "lon"),
				Arguments.of("부산(서비스 영역 밖)", Map.of("vehicle_id", "V1", "ts", "2026-12-17T07:00:01+09:00",
						"lat", 35.18, "lon", 129.08, "speed_kmh", 10, "heading_deg", 0), RejectReason.OUT_OF_AREA, "lat,lon"),
				Arguments.of("음수 속도", with("speed_kmh", -0.1), RejectReason.SPEED_OUT_OF_RANGE, "speed_kmh"),
				Arguments.of("속도 250 초과", with("speed_kmh", 250.1), RejectReason.SPEED_OUT_OF_RANGE, "speed_kmh"),
				Arguments.of("방향 360 초과", with("heading_deg", 360.5), RejectReason.HEADING_OUT_OF_RANGE, "heading_deg"),
				Arguments.of("방향 음수", with("heading_deg", -1), RejectReason.HEADING_OUT_OF_RANGE, "heading_deg"),
				Arguments.of("시간대 없는 시각", with("ts", "2026-12-17T07:00:01"), RejectReason.INVALID_TIMESTAMP, "ts"),
				Arguments.of("날짜 형식 오류", with("ts", "2026/12/17 07:00:01"), RejectReason.INVALID_TIMESTAMP, "ts"),
				Arguments.of("61초 미래", with("ts", "2026-12-17T07:01:11+09:00"), RejectReason.FUTURE_TIMESTAMP, "ts"),
				Arguments.of("1시간 1초 과거", with("ts", "2026-12-17T06:00:09+09:00"), RejectReason.TOO_OLD, "ts"));
	}

	@ParameterizedTest(name = "{0} → {2}")
	@MethodSource("invalidRecords")
	void invalidRecordsAreRejectedWithReason(String name, Object raw, RejectReason reason, String field) {
		ValidationResult result = validator.validate(raw, RECEIVED);

		assertThat(result).isInstanceOf(Invalid.class);
		Invalid inv = (Invalid) result;
		assertThat(inv.reason()).isEqualTo(reason);
		assertThat(inv.field()).isEqualTo(field);
	}

	@Test
	void boundariesAreInclusive() {
		// 정확히 60초 미래, 정확히 1시간 과거, 속도 0·250 은 허용
		assertThat(validator.validate(with("ts", "2026-12-17T07:01:10+09:00"), RECEIVED)).isInstanceOf(Valid.class);
		assertThat(validator.validate(with("ts", "2026-12-17T06:00:10+09:00"), RECEIVED)).isInstanceOf(Valid.class);
		assertThat(validator.validate(with("speed_kmh", 250), RECEIVED)).isInstanceOf(Valid.class);
		assertThat(validator.validate(with("speed_kmh", 0.0), RECEIVED)).isInstanceOf(Valid.class);
	}

	@Test
	void lateButNotTooOldRecordIsAccepted() {
		// 시뮬레이터의 지연 도착(최대 120초)은 수집기에서 거르지 않는다. 판단은 집계 단계 몫
		assertThat(validator.validate(with("ts", "2026-12-17T06:58:10+09:00"), RECEIVED)).isInstanceOf(Valid.class);
	}
}
