package io.roadstream.aggregator.speed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 손으로 계산한 값과 견준다. 계산은 ADR 0026 에 있다. */
class SpeedEstimatorTest {

	static final LinkWindow NOW = new LinkWindow("A", 100 * LinkWindow.SIZE_MS);

	final Map<LinkWindow, SpeedTotal> totals = new HashMap<>();

	/**
	 * 300m 링크. 앞 30분 동안 차들은 40km/h 로 달리고 1km 에 60초씩 섰다. 도로 위의 차 열에 하나가 GPS 를 보내는데,
	 * 이번 5분에는 한 대만 지나갔다. 막혀서 느려진 것(셋째 줄)은 바로 따라가고, 신호에 걸렸는지는 덜 흔들린다.
	 */
	@ParameterizedTest(name = "{0}: 잰 값 {4}, 공개하는 값 {5}")
	@CsvSource({
			"신호에 걸리지 않았다, 40, 27, 0, 40.0, 27.8", // 빌려 낸 속도 26.4 → 0.1 × 40.0 + 0.9 × 26.4
			"신호에 40초 걸렸다, 40, 27, 40, 16.1, 20.6", // 21.1 → 0.1 × 16.1 + 0.9 × 21.1
			"길이 막혀 천천히 달렸다, 12, 90, 0, 12.0, 10.7"}) // 10.6 → 0.1 × 12.0 + 0.9 × 10.6
	void borrowsOnlyTheTimeSpentStanding(String name, double speed, int moving, int standing, double measured, double published) {
		usualTraffic();
		put(NOW, speed, moving, standing);

		assertThat(new SpeedEstimator(1).speedKmh(NOW, totals::get)).isEqualTo(measured);
		assertThat(new SpeedEstimator(0.1).speedKmh(NOW, totals::get)).isEqualTo(published);
	}

	/** 비율만큼은 잰 값을 믿는다. 모든 차가 보내면 앞 구간이 어떻든 잰 값 그대로다. */
	@Test
	void theMoreVehiclesReportTheLessIsBorrowed() {
		usualTraffic();
		put(NOW, 40, 27, 0);

		assertThat(new SpeedEstimator(0.1).speedKmh(NOW, totals::get)).isEqualTo(27.8);
		assertThat(new SpeedEstimator(0.5).speedKmh(NOW, totals::get)).isEqualTo(33.2);
		assertThat(new SpeedEstimator(1).speedKmh(NOW, totals::get)).isEqualTo(40.0);
	}

	@Test
	void enoughPointsNeedNoBorrowing() {
		usualTraffic();
		put(NOW, 40, 179, 0);
		assertThat(new SpeedEstimator(0.1).speedKmh(NOW, totals::get)).isLessThan(40);

		totals.get(NOW).add("V1", 40); // 180번째 점
		assertThat(new SpeedEstimator(0.1).speedKmh(NOW, totals::get)).isEqualTo(40.0);
	}

	@Test
	void nothingToBorrowKeepsTheMeasuredSpeed() {
		put(NOW, 40, 27, 0);
		put(NOW.before(7), 40, 36, 24); // 30분보다 오래됐다
		put(new LinkWindow("B", NOW.before(1).startMs()), 40, 36, 24); // 다른 링크다

		assertThat(new SpeedEstimator(0.1).speedKmh(NOW, totals::get)).isEqualTo(40.0);
	}

	/** 앞 구간의 점을 모두 더해도 180개가 안 되면 있는 만큼만 쓴다. 최근 구간일수록 크게 친다. */
	@Test
	void recentWindowsCountMore() {
		put(NOW, 40, 27, 0);
		put(NOW.before(1), 40, 60, 40);
		put(NOW.before(6), 40, 100, 0);
		assertThat(new SpeedEstimator(0.1).speedKmh(NOW, totals::get)).isEqualTo(31.4); // 조금 전에 신호에 많이 걸렸다

		totals.clear();
		put(NOW, 40, 27, 0);
		put(NOW.before(1), 40, 100, 0);
		put(NOW.before(6), 40, 60, 40);
		assertThat(new SpeedEstimator(0.1).speedKmh(NOW, totals::get)).isEqualTo(37.2); // 30분 전에 신호에 많이 걸렸다
	}

	/** 달린 시간을 알 수 없으므로 앞 구간을 통째로 빌린다: 앞 30분의 평균 24km/h 로 160점을 채우면 3,840 ÷ 180 = 21.3km/h */
	@Test
	void vehicleSeenOnlyStandingBorrowsEverything() {
		usualTraffic();
		put(NOW, 0, 0, 20);

		assertThat(new SpeedEstimator(0.1).speedKmh(NOW, totals::get)).isEqualTo(19.2); // 0.1 × 0 + 0.9 × 21.3
	}

	@ParameterizedTest
	@ValueSource(doubles = {0, -0.1, 1.1, Double.NaN})
	void shareMustBeBetweenZeroAndOne(double share) {
		assertThatThrownBy(() -> new SpeedEstimator(share)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("비율");
	}

	/** 앞 30분: 구간마다 차들이 모두 400m 를 36초 달리고 24초 섰다. 평균 24km/h. */
	private void usualTraffic() {
		for (int i = 1; i <= SpeedEstimator.LOOK_BACK; i++) {
			put(NOW.before(i), 40, 36, 24);
		}
	}

	private void put(LinkWindow window, double speedKmh, int moving, int standing) {
		SpeedTotal total = new SpeedTotal();
		for (int i = 0; i < moving; i++) {
			total.add("V1", speedKmh);
		}
		for (int i = 0; i < standing; i++) {
			total.add("V1", 0);
		}
		totals.put(window, total);
	}
}
