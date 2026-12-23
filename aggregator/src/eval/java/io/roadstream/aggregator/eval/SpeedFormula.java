package io.roadstream.aggregator.eval;

import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 비교한 대표속도 식. 모두 교과서에 있는 방식이다.
 *
 * <p>점이 일정한 간격(1초)으로 오므로, 점 속도의 산술평균은 (속도 × 1초)의 합 ÷ (1초)의 합, 곧 거리의 합 ÷ 시간의 합이
 * 되어 참값의 정의와 같아진다. 느린 차는 링크에 오래 머물러 점을 많이 남기므로 저절로 큰 비중을 갖는다.
 * 조화평균은 한 지점을 지나는 차를 한 대에 한 번씩 재는 검지기에 맞는 식이다.
 */
enum SpeedFormula {

	POINT_MEAN("점 속도 산술평균 (채택)") {
		@Override
		double speedKmh(List<MatchedPoint> points) {
			return MatchedPoint.total(points).speedKmh(); // 운영 코드 그대로
		}
	},

	POINT_HARMONIC_MEAN("점 속도 조화평균") {
		@Override
		double speedKmh(List<MatchedPoint> points) {
			return points.size() / points.stream().mapToDouble(p -> 1 / notZero(p.speedKmh())).sum();
		}
	},

	VEHICLE_MEAN("차량별 평균의 산술평균") {
		@Override
		double speedKmh(List<MatchedPoint> points) {
			return byVehicle(points).stream().mapToDouble(SpeedFormula::mean).average().orElseThrow();
		}
	},

	VEHICLE_HARMONIC_MEAN("차량별 평균의 조화평균") {
		@Override
		double speedKmh(List<MatchedPoint> points) {
			Collection<List<MatchedPoint>> vehicles = byVehicle(points);
			return vehicles.size() / vehicles.stream().mapToDouble(v -> 1 / notZero(mean(v))).sum();
		}
	},

	OFFSET_DIFFERENCE("위치 차이 ÷ 시간") {
		@Override
		double speedKmh(List<MatchedPoint> points) {
			double meters = 0;
			double seconds = 0;
			for (int i = 1; i < points.size(); i++) {
				MatchedPoint from = points.get(i - 1);
				MatchedPoint to = points.get(i);
				if (from.vehicleId().equals(to.vehicleId()) && to.tsMs() - from.tsMs() <= MAX_GAP_MS) {
					meters += to.offsetM() - from.offsetM();
					seconds += (to.tsMs() - from.tsMs()) / 1000.0;
				}
			}
			return seconds == 0 ? Double.NaN : Math.max(0, 3.6 * meters / seconds); // 한 차가 점을 하나만 남긴 링크는 값을 낼 수 없다
		}
	};

	private static final long MAX_GAP_MS = 60_000;

	final String label;

	SpeedFormula(String label) {
		this.label = label;
	}

	/** @param points 한 링크, 한 5분 구간의 점. 같은 차량끼리 시간 순서로 놓여 있다. 값을 낼 수 없으면 NaN */
	abstract double speedKmh(List<MatchedPoint> points);

	private static double mean(List<MatchedPoint> points) {
		return points.stream().mapToDouble(MatchedPoint::speedKmh).average().orElseThrow();
	}

	/** 선 차의 속도 0 으로 나눌 수 없어 1km/h 로 본다. */
	private static double notZero(double speedKmh) {
		return Math.max(1, speedKmh);
	}

	private static Collection<List<MatchedPoint>> byVehicle(List<MatchedPoint> points) {
		return points.stream().collect(Collectors.groupingBy(MatchedPoint::vehicleId)).values();
	}
}
