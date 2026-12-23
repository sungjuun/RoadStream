package io.roadstream.api.speed;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/** 5분 구간의 시각 계산. */
final class SpeedWindow {

	static final Duration SIZE = Duration.ofMinutes(5);

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private SpeedWindow() {
	}

	/** 이 시각까지 끝난 구간 가운데 가장 최근 것의 시작 시각. */
	static Instant lastEndedBy(Instant time) {
		long size = SIZE.toMillis();
		return Instant.ofEpochMilli(Math.floorDiv(time.toEpochMilli(), size) * size - size);
	}

	static OffsetDateTime inSeoul(Instant time) {
		return time.atZone(SEOUL).toOffsetDateTime();
	}
}
