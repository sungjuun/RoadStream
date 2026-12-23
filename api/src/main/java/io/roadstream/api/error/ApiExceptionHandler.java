package io.roadstream.api.error;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 실패한 이유를 HTTP 상태 코드로 바꾼다. */
@RestControllerAdvice
class ApiExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	/** 저장소를 다시 시작하는 데 걸리는 시간쯤 기다렸다가 다시 요청하라고 알려 준다. */
	private static final String RETRY_AFTER_SECONDS = "5";

	@ExceptionHandler(LinkNotFoundException.class)
	ResponseEntity<ErrorResponse> linkNotFound(LinkNotFoundException ex) {
		return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse("LINK_NOT_FOUND", ex.getMessage()));
	}

	@ExceptionHandler(InvalidPeriodException.class)
	ResponseEntity<ErrorResponse> invalidPeriod(InvalidPeriodException ex) {
		return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_PERIOD", ex.getMessage()));
	}

	/** Redis 와 PostgreSQL 의 오류를 Spring 이 모두 이 예외로 바꿔 준다. */
	@ExceptionHandler(DataAccessException.class)
	ResponseEntity<ErrorResponse> storeUnavailable(DataAccessException ex) {
		log.warn("저장소에서 읽지 못했다, 503 응답", ex);
		return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
				.header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
				.body(new ErrorResponse("STORE_UNAVAILABLE", "잠시 후 다시 요청한다"));
	}
}
