package io.roadstream.collector.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.roadstream.collector.publish.PublishFailedException;

/** 요청 전체가 실패하는 경우를 HTTP 상태 코드로 바꾼다. */
@RestControllerAdvice
public class ApiExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	/** Kafka 장애가 보통 몇 초 안에 회복되므로, 그만큼 기다렸다가 다시 보내라고 알려 준다. */
	static final String RETRY_AFTER_SECONDS = "5";

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<ErrorResponse> malformed(HttpMessageNotReadableException ex) {
		return ResponseEntity.badRequest()
				.body(new ErrorResponse("MALFORMED_JSON", "본문은 GPS 레코드의 JSON 배열이어야 한다"));
	}

	@ExceptionHandler(BatchTooLargeException.class)
	ResponseEntity<ErrorResponse> tooLarge(BatchTooLargeException ex) {
		return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
				.body(new ErrorResponse("BATCH_TOO_LARGE", ex.getMessage()));
	}

	@ExceptionHandler(PublishFailedException.class)
	ResponseEntity<ErrorResponse> kafkaUnavailable(PublishFailedException ex) {
		log.warn("Kafka 저장 실패, 503 응답: {}", ex.getMessage(), ex.getCause());
		return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
				.header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
				.body(new ErrorResponse("KAFKA_UNAVAILABLE", "잠시 후 같은 배치를 다시 보낸다"));
	}
}
