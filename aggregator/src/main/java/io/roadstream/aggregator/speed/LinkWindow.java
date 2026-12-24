package io.roadstream.aggregator.speed;

import java.time.Duration;

/** 대표속도를 내는 단위: 링크 하나의 5분 구간. 시작 시각은 포함하고 끝 시각은 포함하지 않는다. */
public record LinkWindow(String linkId, long startMs) {

	public static final long SIZE_MS = Duration.ofMinutes(5).toMillis();

	/** 측정 시각이 속한 구간. 5분 단위로 내린다 (09:07:12 에 잰 점 → 09:05 구간). */
	public static LinkWindow at(String linkId, long eventTsMs) {
		return new LinkWindow(linkId, Math.floorDiv(eventTsMs, SIZE_MS) * SIZE_MS);
	}

	public long endMs() {
		return startMs + SIZE_MS;
	}

	/** 같은 링크의 앞 구간. 1이면 바로 앞이다. */
	public LinkWindow before(int count) {
		return new LinkWindow(linkId, startMs - count * SIZE_MS);
	}
}
