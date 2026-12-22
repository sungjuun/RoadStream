package io.roadstream.collector.validation;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import io.roadstream.collector.config.CollectorProperties;
import io.roadstream.collector.model.GpsEvent;
import io.roadstream.collector.validation.ValidationResult.Invalid;
import io.roadstream.collector.validation.ValidationResult.Valid;

/**
 * GPS 레코드 검증·정규화.
 *
 * <p>요청 본문을 미리 DTO 로 바인딩하지 않고 Map 으로 받아 여기서 직접 검사한다.
 * DTO 바인딩은 레코드 하나만 잘못돼도 요청 전체가 400 이 되기 때문이다.
 * 실제 단말 데이터에는 불량이 늘 섞여 있으므로 레코드 단위로 받고 거르는 편이 맞다.
 *
 * <p>검사는 "형식 → 값 범위 → 시각" 순서로 하고, 처음 걸린 사유 하나만 돌려준다.
 * 수집기는 명백히 잘못된 값만 거른다. 늦게 도착한 데이터를 집계에 넣을지는 집계 단계가 정한다.
 */
@Component
public class GpsValidator {

	static final Pattern VEHICLE_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
	static final double MAX_SPEED_KMH = 250.0;

	private final CollectorProperties props;

	public GpsValidator(CollectorProperties props) {
		this.props = props;
	}

	public ValidationResult validate(Object raw, long receivedTsMs) {
		if (!(raw instanceof Map<?, ?> rec)) {
			return new Invalid(RejectReason.NOT_AN_OBJECT, null, "배열 원소는 JSON 객체여야 한다");
		}

		// 1) 필수 필드와 타입
		for (String field : new String[] { "vehicle_id", "ts", "lat", "lon", "speed_kmh", "heading_deg" }) {
			if (rec.get(field) == null) {
				return new Invalid(RejectReason.MISSING_FIELD, field, null);
			}
		}
		if (!(rec.get("vehicle_id") instanceof String vehicleId)) {
			return new Invalid(RejectReason.INVALID_TYPE, "vehicle_id", "문자열이어야 한다");
		}
		if (!(rec.get("ts") instanceof String ts)) {
			return new Invalid(RejectReason.INVALID_TYPE, "ts", "ISO 8601 문자열이어야 한다");
		}
		for (String field : new String[] { "lat", "lon", "speed_kmh", "heading_deg" }) {
			if (!isNumber(rec.get(field))) {
				return new Invalid(RejectReason.INVALID_TYPE, field, "숫자여야 한다");
			}
		}
		double lat = ((Number) rec.get("lat")).doubleValue();
		double lon = ((Number) rec.get("lon")).doubleValue();
		double speed = ((Number) rec.get("speed_kmh")).doubleValue();
		double heading = ((Number) rec.get("heading_deg")).doubleValue();

		// 2) 값 범위
		if (!VEHICLE_ID.matcher(vehicleId).matches()) {
			return new Invalid(RejectReason.INVALID_VEHICLE_ID, "vehicle_id", "영문·숫자·_·- 1~64자");
		}
		if (lat < -90 || lat > 90) {
			return new Invalid(RejectReason.LAT_OUT_OF_RANGE, "lat", String.valueOf(lat));
		}
		if (lon < -180 || lon > 180) {
			return new Invalid(RejectReason.LON_OUT_OF_RANGE, "lon", String.valueOf(lon));
		}
		if (!props.serviceArea().contains(lat, lon)) {
			return new Invalid(RejectReason.OUT_OF_AREA, "lat,lon", lat + "," + lon);
		}
		if (speed < 0 || speed > MAX_SPEED_KMH) {
			return new Invalid(RejectReason.SPEED_OUT_OF_RANGE, "speed_kmh", String.valueOf(speed));
		}
		if (heading < 0 || heading > 360) {
			return new Invalid(RejectReason.HEADING_OUT_OF_RANGE, "heading_deg", String.valueOf(heading));
		}

		// 3) 시각: 시간대가 반드시 있어야 한다 (없으면 어느 시간대 기준인지 알 수 없음)
		long eventTsMs;
		try {
			eventTsMs = OffsetDateTime.parse(ts, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli();
		}
		catch (DateTimeParseException ex) {
			return new Invalid(RejectReason.INVALID_TIMESTAMP, "ts", ts);
		}
		if (eventTsMs - receivedTsMs > props.maxFutureSkew().toMillis()) {
			return new Invalid(RejectReason.FUTURE_TIMESTAMP, "ts", ts);
		}
		if (receivedTsMs - eventTsMs > props.maxAge().toMillis()) {
			return new Invalid(RejectReason.TOO_OLD, "ts", ts);
		}

		return new Valid(new GpsEvent(GpsEvent.SCHEMA_VERSION, vehicleId, eventTsMs, receivedTsMs,
				lat, lon, speed, heading % 360.0));
	}

	/** JSON 숫자만 인정한다. 문자열 "37.5" 나 true 는 숫자가 아니다. NaN·무한대도 거부. */
	private static boolean isNumber(Object value) {
		return value instanceof Number n && Double.isFinite(n.doubleValue());
	}
}
