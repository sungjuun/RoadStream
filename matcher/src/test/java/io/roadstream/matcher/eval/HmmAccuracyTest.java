package io.roadstream.matcher.eval;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.roadstream.matcher.SampleData;
import io.roadstream.matcher.hmm.HmmParams;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;

/**
 * 고정된 표본에서 정확도가 기준 아래로 떨어지면 실패한다. 코드를 고치다 정확도를 떨어뜨리는 일을 막는 안전장치다.
 * 전체 데이터로 잰 값은 docs/metrics.md 에 있다.
 */
class HmmAccuracyTest {

	@Test
	void accuracyDoesNotDropBelowTheFloor() {
		Accuracy accuracy = accuracy(HmmParams.DEFAULT);

		// 2026-12-23 에 잰 값: 95.0 / 97.4 / 91.1 / 0.00 / 99.1 / 2.8 / 1.8
		assertThat(accuracy.all()).isGreaterThan(94.5);
		assertThat(accuracy.moving()).isGreaterThan(97);
		assertThat(accuracy.stopped()).isGreaterThan(90.5);
		assertThat(accuracy.opposite()).isLessThan(0.1);
		assertThat(accuracy.boundary()).isGreaterThan(98.5);
		assertThat(accuracy.falsePass()).isLessThan(3.5);
		assertThat(accuracy.missed()).isLessThan(2.5);
	}

	@Test
	void eachCueKeepsHelping() {
		Accuracy baseline = Accuracy.of(SampleData.DATA, SampleData.NETWORK,
				Baselines.NEAREST_WITH_HEADING.match(SampleData.DATA, SampleData.NETWORK));
		Accuracy withoutStopRule = accuracy(HmmParams.WITH_HEADING_AND_SPEED);
		Accuracy all = accuracy(HmmParams.DEFAULT);

		assertThat(withoutStopRule.all()).isGreaterThan(baseline.all() + 5);
		assertThat(all.all()).isGreaterThan(withoutStopRule.all() + 10);
	}

	private static Accuracy accuracy(HmmParams params) {
		return Accuracy.of(SampleData.DATA, SampleData.NETWORK,
				HmmRun.of(SampleData.DATA, SampleData.NETWORK, params, Timing.DEFAULT).matched());
	}
}
