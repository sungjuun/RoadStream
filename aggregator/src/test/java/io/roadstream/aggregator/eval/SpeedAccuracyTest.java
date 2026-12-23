package io.roadstream.aggregator.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.roadstream.aggregator.eval.Truth.Travel;
import io.roadstream.aggregator.speed.LinkWindow;

/**
 * 고정된 표본에서 대표속도의 오차가 기준보다 커지면 실패한다. 코드를 고치다 정확도를 떨어뜨리는 일을 막는 안전장치다.
 * 전체 데이터로 잰 값은 docs/metrics.md 에 있다.
 */
class SpeedAccuracyTest {

	static final Path SAMPLE = Path.of("src/test/resources/sample");

	static RoadLinks links;
	static Map<LinkWindow, Travel> truth;
	static Map<LinkWindow, List<MatchedPoint>> points;

	@BeforeAll
	static void read() throws IOException {
		links = RoadLinks.read(SAMPLE.resolve("links.geojson"));
		truth = Truth.read(SAMPLE.resolve("truth.jsonl"), links).travels();
		points = MatchedPoint.byWindow(MatchedPoint.read(SAMPLE.resolve("matched.jsonl")));
	}

	@Test
	void errorStaysBelowTheLimit() {
		Score score = score(SpeedFormula.POINT_MEAN);

		// 2026-12-23 에 잰 값: 340 / 97.4 / 1.81 / +0.12 / 94.9
		assertThat(score.windows()).isEqualTo(340);
		assertThat(score.covered()).isGreaterThan(97);
		assertThat(score.error()).isLessThan(1.9);
		assertThat(Math.abs(score.bias())).isLessThan(0.3);
		assertThat(score.sameLevel()).isGreaterThan(94);
	}

	/** 차량이 20대뿐이라 전체 데이터에서보다 차이가 작지만 순서는 같다. */
	@Test
	void otherFormulasAreWorse() {
		double chosen = score(SpeedFormula.POINT_MEAN).error();

		assertThat(score(SpeedFormula.VEHICLE_HARMONIC_MEAN).error()).isGreaterThan(chosen + 0.2);
		assertThat(score(SpeedFormula.VEHICLE_MEAN).error()).isGreaterThan(chosen + 0.5);
		assertThat(score(SpeedFormula.OFFSET_DIFFERENCE).error()).isGreaterThan(chosen + 1);
		assertThat(score(SpeedFormula.POINT_HARMONIC_MEAN).error()).isGreaterThan(chosen + 4);
	}

	private static Score score(SpeedFormula formula) {
		Map<LinkWindow, Double> speeds = new HashMap<>();
		points.forEach((window, list) -> {
			double speed = formula.speedKmh(list);
			if (!Double.isNaN(speed)) {
				speeds.put(window, speed);
			}
		});
		return Score.of(truth, speeds, links);
	}
}
