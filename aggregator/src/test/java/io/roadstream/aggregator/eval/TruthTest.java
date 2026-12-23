package io.roadstream.aggregator.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.roadstream.aggregator.eval.RoadLinks.Link;
import io.roadstream.aggregator.eval.Truth.Travel;
import io.roadstream.aggregator.speed.LinkWindow;

/** 참값이 틀리면 오차 표 전체가 틀리므로, 손으로 계산할 수 있는 작은 예로 확인한다. */
class TruthTest {

	static final long START = Instant.parse("2026-12-17T07:00:00Z").toEpochMilli();

	/** 1 → 2 → 3 → 4 로 이어지는 길. 가운데 링크는 5m 로 짧다. */
	static final RoadLinks LINKS = new RoadLinks(List.of(
			new Link("A", 1, 2, 100, "primary", ""),
			new Link("SHORT", 2, 3, 5, "primary", ""),
			new Link("B", 3, 4, 100, "primary", "")));

	@TempDir
	Path folder;

	@Test
	void speedIsTotalDistanceOverTotalTime() throws IOException {
		// 한 대는 1초에 10m, 다른 한 대는 1초에 5m 를 달리다 1초를 서 있었다
		Map<LinkWindow, Travel> truth = read(
				row("V1", 0, "A", 0), row("V1", 1, "A", 10),
				row("V2", 0, "A", 0), row("V2", 1, "A", 5), row("V2", 2, "A", 5));

		assertThat(truth).containsOnlyKeys(new LinkWindow("A", START));
		assertThat(speed(truth, "A", 0)).isEqualTo(3.6 * 15 / 3, within(1e-9));
	}

	@Test
	void secondThatCrossesLinksIsSplitByDistance() throws IOException {
		// 1초에 20m: A 의 마지막 10m, SHORT 5m, B 의 처음 5m. 짧은 링크에는 위치가 한 번도 남지 않는다
		Map<LinkWindow, Travel> truth = read(row("V1", 0, "A", 90), row("V1", 1, "B", 5));

		assertThat(truth).containsOnlyKeys(new LinkWindow("A", START), new LinkWindow("SHORT", START), new LinkWindow("B", START));
		assertThat(List.of("A", "SHORT", "B")).allSatisfy(link -> assertThat(speed(truth, link, 0)).isEqualTo(72, within(1e-9)));
	}

	@Test
	void linkTouchedOnlyAtItsEndIsNotTravelled() throws IOException {
		Map<LinkWindow, Travel> truth = read(row("V1", 0, "A", 100), row("V1", 1, "SHORT", 5));

		assertThat(truth).containsOnlyKeys(new LinkWindow("SHORT", START));
	}

	@Test
	void newTripStartingElsewhereIsNotATravel() throws IOException {
		assertThat(read(row("V1", 0, "B", 100), row("V1", 1, "A", 0))).isEmpty();
	}

	@Test
	void windowsStartEveryFiveMinutes() throws IOException {
		Map<LinkWindow, Travel> truth = read(row("V1", 298, "A", 0), row("V1", 299, "A", 10), row("V1", 300, "A", 20), row("V1", 301, "A", 40));

		assertThat(truth).containsOnlyKeys(new LinkWindow("A", START), new LinkWindow("A", START + 300_000));
		assertThat(speed(truth, "A", 300)).isEqualTo(72, within(1e-9));
	}

	private static double speed(Map<LinkWindow, Travel> truth, String link, int windowStartSeconds) {
		return truth.get(new LinkWindow(link, START + windowStartSeconds * 1000L)).speedKmh();
	}

	private Map<LinkWindow, Travel> read(String... rows) throws IOException {
		return Truth.read(Files.write(folder.resolve("truth.jsonl"), List.of(rows)), LINKS).travels();
	}

	private static String row(String vehicle, int second, String link, double offset) {
		return "{\"vehicle_id\":\"%s\",\"ts\":\"%s\",\"link_id\":\"%s\",\"offset_m\":%s}"
				.formatted(vehicle, Instant.ofEpochMilli(START + second * 1000L), link, offset);
	}
}
