package io.roadstream.aggregator.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.roadstream.aggregator.speed.LinkWindow;

class JamOnsetTest {

	@TempDir
	Path folder;

	@Test
	void startsWhenTheSpeedBeginsToDropAndLastsTwentyMinutes() throws IOException {
		// 10:39 에 가장 심해지고 그 2분 전부터 느려진다 → 10:37 이 든 10:35 구간부터
		Path meta = write("""
				{"config": {"simulation": {"start": "2026-12-17T10:00:00+09:00"},
				            "congestion": {"ramp_minutes": 2.0, "rules": [{"name": "서강로", "time": "10:39-11:30"}, {"name": "출근길", "time": "7:30-9:00"}]}},
				 "congested_links": {"서강로": ["A", "B"], "출근길": ["C"]}}
				""");

		assertThat(JamOnset.read(meta)).containsExactlyInAnyOrder(
				window("A", "10:35"), window("A", "10:40"), window("A", "10:45"), window("A", "10:50"),
				window("B", "10:35"), window("B", "10:40"), window("B", "10:45"), window("B", "10:50"),
				window("C", "07:25"), window("C", "07:30"), window("C", "07:35"), window("C", "07:40"));
	}

	@Test
	void recordsWithoutLinkListsHaveNoOnset() throws IOException {
		Path meta = write("""
				{"config": {"simulation": {"start": "2026-12-17T10:00:00+09:00"},
				            "congestion": {"ramp_minutes": 2.0, "rules": [{"name": "서강로", "time": "10:39-11:30"}]}}}
				""");

		assertThat(JamOnset.read(meta)).isEmpty();
		assertThat(JamOnset.read(folder.resolve("없는 파일"))).isEmpty();
	}

	private Path write(String json) throws IOException {
		return Files.writeString(folder.resolve("run_meta.json"), json);
	}

	private static LinkWindow window(String linkId, String start) {
		return new LinkWindow(linkId, OffsetDateTime.parse("2026-12-17T" + start + ":00+09:00").toInstant().toEpochMilli());
	}
}
