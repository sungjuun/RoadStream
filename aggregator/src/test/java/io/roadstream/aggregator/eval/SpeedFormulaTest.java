package io.roadstream.aggregator.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * 식을 고른 이유를 작은 예로 보여 준다. 100m 링크를 한 대는 36km/h(10초), 다른 한 대는 18km/h(20초)로 지나며 1초에 한 점씩 보냈다.
 * 달린 거리 200m ÷ 걸린 시간 30초 = 24km/h 가 참값이다.
 */
class SpeedFormulaTest {

	static final List<MatchedPoint> POINTS = points();

	@Test
	void meanOfPointsIsDistanceOverTimeBecauseSlowCarsLeaveMorePoints() {
		assertThat(SpeedFormula.POINT_MEAN.speedKmh(POINTS)).isEqualTo(24, within(1e-9));
	}

	@Test
	void harmonicMeanFitsOneValuePerVehicleNotPoints() {
		assertThat(SpeedFormula.VEHICLE_HARMONIC_MEAN.speedKmh(POINTS)).isEqualTo(24, within(1e-9));
		assertThat(SpeedFormula.POINT_HARMONIC_MEAN.speedKmh(POINTS)).isLessThan(22); // 느린 차를 두 번 무겁게 센다
		assertThat(SpeedFormula.VEHICLE_MEAN.speedKmh(POINTS)).isEqualTo(27, within(1e-9)); // 느린 차를 가볍게 센다
	}

	@Test
	void offsetDifferenceNeedsTwoPointsOfOneVehicle() {
		assertThat(SpeedFormula.OFFSET_DIFFERENCE.speedKmh(POINTS)).isEqualTo(24, within(0.3));
		assertThat(SpeedFormula.OFFSET_DIFFERENCE.speedKmh(POINTS.subList(0, 1))).isNaN();
	}

	private static List<MatchedPoint> points() {
		List<MatchedPoint> points = new ArrayList<>();
		for (int second = 0; second < 10; second++) {
			points.add(new MatchedPoint("FAST", second * 1000L, "A", 10 * second, 36, 0));
		}
		for (int second = 0; second < 20; second++) {
			points.add(new MatchedPoint("SLOW", second * 1000L, "A", 5 * second, 18, 0));
		}
		return points;
	}
}
