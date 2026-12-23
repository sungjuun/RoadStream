package io.roadstream.api.error;

/** 요청이 실패했을 때의 응답 본문. 수집기와 같은 모양이다. */
record ErrorResponse(String error, String message) {
}
