package io.roadstream.collector.validation;

/** 레코드 거부 사유. API 응답과 DLQ 메시지, 지표 태그에 그대로 쓰인다. */
public enum RejectReason {
	/** 배열 원소가 JSON 객체가 아님. */
	NOT_AN_OBJECT,
	/** 필수 필드 누락 (또는 null). */
	MISSING_FIELD,
	/** 필드 타입이 틀림 (예: 숫자 자리에 문자열). */
	INVALID_TYPE,
	/** vehicle_id 형식 오류. */
	INVALID_VEHICLE_ID,
	LAT_OUT_OF_RANGE,
	LON_OUT_OF_RANGE,
	/** 좌표는 유효하지만 서비스 영역 밖. */
	OUT_OF_AREA,
	SPEED_OUT_OF_RANGE,
	HEADING_OUT_OF_RANGE,
	/** ts 가 ISO 8601(시간대 포함) 형식이 아님. */
	INVALID_TIMESTAMP,
	/** 측정 시각이 수신 시각보다 허용치 넘게 미래 (단말 시계 오류). */
	FUTURE_TIMESTAMP,
	/** 측정 시각이 수신 시각보다 허용치 넘게 과거. */
	TOO_OLD
}
