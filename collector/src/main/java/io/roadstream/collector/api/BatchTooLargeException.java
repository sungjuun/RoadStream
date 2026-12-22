package io.roadstream.collector.api;

public class BatchTooLargeException extends RuntimeException {

	private final int max;

	public BatchTooLargeException(int size, int max) {
		super("배치 크기 " + size + " 가 최대 " + max + " 를 넘는다");
		this.max = max;
	}

	public int max() {
		return max;
	}
}
