package io.roadstream.collector.publish;

/** Kafka 저장 확인을 받지 못함. API 는 503 으로 응답하고 클라이언트가 재시도한다. */
public class PublishFailedException extends RuntimeException {

	public PublishFailedException(String message, Throwable cause) {
		super(message, cause);
	}
}
