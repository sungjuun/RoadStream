package io.roadstream.collector.validation;

import io.roadstream.collector.model.GpsEvent;

/** 레코드 하나의 검증 결과: 정상(정규화된 이벤트) 또는 거부(사유). */
public sealed interface ValidationResult {

	record Valid(GpsEvent event) implements ValidationResult {
	}

	record Invalid(RejectReason reason, String field, String detail) implements ValidationResult {
	}
}
