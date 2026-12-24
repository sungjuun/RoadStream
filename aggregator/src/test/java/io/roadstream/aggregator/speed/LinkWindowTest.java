package io.roadstream.aggregator.speed;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LinkWindowTest {

	@ParameterizedTest
	@CsvSource({
			"2026-12-23T09:00:00.000+09:00, 09:00",
			"2026-12-23T09:04:59.999+09:00, 09:00", // 끝 시각 직전까지
			"2026-12-23T09:05:00.000+09:00, 09:05", // 끝 시각은 다음 구간이다
			"2026-12-23T09:07:12.000+09:00, 09:05"})
	void pointBelongsToTheWindowItWasMeasuredIn(OffsetDateTime measured, String expected) {
		LinkWindow window = LinkWindow.at("A", measured.toInstant().toEpochMilli());

		OffsetDateTime start = OffsetDateTime.parse("2026-12-23T" + expected + ":00+09:00");
		assertThat(window).isEqualTo(new LinkWindow("A", start.toInstant().toEpochMilli()));
		assertThat(window.endMs()).isEqualTo(start.plusMinutes(5).toInstant().toEpochMilli());
	}

	@Test
	void knowsTheWindowsBeforeIt() {
		LinkWindow window = LinkWindow.at("A", OffsetDateTime.parse("2026-12-23T00:07:00+09:00").toInstant().toEpochMilli());

		assertThat(window.before(1).endMs()).isEqualTo(window.startMs());
		assertThat(window.before(6)).isEqualTo(LinkWindow.at("A", OffsetDateTime.parse("2026-12-22T23:35:00+09:00").toInstant().toEpochMilli()));
	}
}
