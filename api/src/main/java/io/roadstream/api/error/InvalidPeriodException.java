package io.roadstream.api.error;

/** 조회 기간(from, to)이 잘못됐다. */
public class InvalidPeriodException extends RuntimeException {

	public InvalidPeriodException(String message) {
		super(message);
	}
}
