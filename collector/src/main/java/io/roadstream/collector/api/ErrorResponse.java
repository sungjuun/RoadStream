package io.roadstream.collector.api;

/** 요청 전체가 실패했을 때의 응답 본문. */
public record ErrorResponse(String error, String message) {
}
