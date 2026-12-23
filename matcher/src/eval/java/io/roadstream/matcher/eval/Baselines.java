package io.roadstream.matcher.eval;

import java.util.Comparator;
import java.util.List;

import io.roadstream.matcher.eval.Dataset.Observation;
import io.roadstream.matcher.hmm.GpsPoint;
import io.roadstream.matcher.network.Candidate;
import io.roadstream.matcher.network.RoadNetwork;

/** 비교 기준이 되는 단순한 방식들. 점 하나만 보고 정하며 앞뒤 점을 보지 않는다. */
enum Baselines {

	/** 가장 가까운 링크. 양방향 도로는 상행과 하행의 형상이 같아 둘 중 아무거나 고르게 된다. */
	NEAREST {
		@Override
		double cost(Candidate candidate, GpsPoint gps) {
			return candidate.distance();
		}
	},

	/** 거리와 진행 방향의 차이를 함께 본다. 느리면 단말의 방향 값을 믿을 수 없어 거리만 본다. */
	NEAREST_WITH_HEADING {
		@Override
		double cost(Candidate candidate, GpsPoint gps) {
			double cost = Math.pow(candidate.distance() / 10, 2);
			if (gps.speedKmh() >= 10) {
				cost += Math.pow(angleBetween(candidate.heading(), gps.headingDeg()) / 20, 2);
			}
			return cost;
		}
	};

	private static final double RADIUS_METERS = 50;

	abstract double cost(Candidate candidate, GpsPoint gps);

	int[] match(Dataset data, RoadNetwork network) {
		return data.observations().stream().mapToInt(o -> match(o, network)).toArray();
	}

	private int match(Observation observation, RoadNetwork network) {
		GpsPoint gps = observation.gps();
		double x = network.projection().x(gps.lon());
		double y = network.projection().y(gps.lat());
		List<Candidate> candidates = network.candidates(x, y, RADIUS_METERS);
		return candidates.stream().min(Comparator.comparingDouble(c -> cost(c, gps))).map(Candidate::link).orElse(Accuracy.UNMATCHED);
	}

	/** 두 방위각의 차이 (0~180도). 350도와 10도의 차이는 20도다. */
	private static double angleBetween(double a, double b) {
		double difference = Math.abs(a - b) % 360;
		return difference > 180 ? 360 - difference : difference;
	}
}
