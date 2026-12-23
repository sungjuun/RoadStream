package io.roadstream.matcher.hmm;

import io.roadstream.matcher.network.Candidate;
import io.roadstream.matcher.network.RoadNetwork;

/**
 * HMM 의 점수식. "이 후보가 얼마나 그럴듯한가"를 두 가지로 매긴다.
 *
 * <ul>
 * <li>관측 점수: 그 자리에 있었다면 GPS 가 이렇게 찍힐 만한가 (거리, 방향, 정지 위치)
 * <li>이동 점수: 직전 자리에서 이 자리까지 그 시간에 도로로 갈 만한가
 * </ul>
 *
 * <p>확률에 로그를 취한 값이라 0 이 최고이고 작을수록 그럴듯하지 않다. 로그를 쓰면 확률의 곱이 합이 되어
 * 점이 많아져도 0 으로 뭉개지지 않는다. 모든 후보에 똑같이 붙는 상수는 비교에 영향이 없어 뺐다.
 */
final class HmmModel {

	private static final double BACKWARD_SLACK_METERS = 40; // GPS 흔들림으로 뒤로 간 것처럼 보일 수 있는 거리
	private static final double MAX_SPEED_MPS = 45; // 162km/h
	private static final double MAX_SPEED_MARGIN_METERS = 60; // 두 점의 GPS 오차 몫
	private static final double STOPPED_KMH = 3;
	private static final double STOP_DECAY_METERS = 20; // 링크에 들어선 지 이만큼 지날 때마다 정지 벌점이 1/e 로 준다

	private final RoadNetwork network;
	private final HmmParams params;

	HmmModel(RoadNetwork network, HmmParams params) {
		this.network = network;
		this.params = params;
	}

	/** 관측 점수. 오차가 정규분포라고 보면 로그 확률은 -(거리/표준편차)²/2 다. */
	double emission(Candidate candidate, GpsPoint gps) {
		double score = -0.5 * square(candidate.distance() / params.gpsSigma());
		if (params.headingSigma() > 0 && gps.speedKmh() >= params.headingMinSpeedKmh()) {
			score -= 0.5 * square(angleBetween(candidate.heading(), gps.headingDeg()) / params.headingSigma());
		}
		if (gps.speedKmh() < STOPPED_KMH) {
			score -= stopPenalty(candidate);
		}
		return score;
	}

	/**
	 * 서 있는 차에 주는 벌점. 정지선은 링크가 끝나는 곳이라 앞뒤 링크와의 거리가 거의 같고, 서 있으면 방향도 쓸 수 없다.
	 * 신호를 기다리는 차는 교차로에 들어가기 전에 서므로, 교차로를 막 지난 자리(링크 시작점 근처)에 서 있다고 보는
	 * 후보를 덜 그럴듯하게 본다. 차가 신호 앞 대기행렬에 있을 확률이 높다는 관찰(Hofleitner 외, 2012)을 점수로 옮긴 것이다.
	 */
	private double stopPenalty(Candidate candidate) {
		return params.stopPenalty() * Math.exp(-candidate.offset() / STOP_DECAY_METERS);
	}

	/** 두 점 사이에 움직였을 거리(m). */
	double expectedDistance(Layer before, Layer now) {
		if (params.distanceFromSpeed()) {
			double meanMps = (before.speedKmh() + now.speedKmh()) / 2 / 3.6;
			return meanMps * seconds(before, now);
		}
		return Math.hypot(now.x() - before.x(), now.y() - before.y());
	}

	/**
	 * 이동 점수. 도로로 달린 거리가 예상 이동거리와 다를수록 낮다. 그 시간에 갈 수 없는 거리면 음의 무한대.
	 * 옆 도로로 건너뛰려면 멀리 돌아가야 하므로, GPS 가 잠깐 옆 도로에 찍혀도 원래 도로가 이긴다.
	 */
	double transition(Layer before, int from, Layer now, int to, double expectedDistance) {
		double route = routeDistance(before, from, now, to);
		if (route > MAX_SPEED_MPS * seconds(before, now) + MAX_SPEED_MARGIN_METERS) {
			return Double.NEGATIVE_INFINITY;
		}
		return -Math.abs(route - expectedDistance) / params.distanceBeta();
	}

	/**
	 * 도로를 따라 달린 거리. 같은 링크에서 조금 뒤로 간 것은 한 바퀴 돈 것이 아니라 GPS 흔들림으로 보고 음수로 돌려준다.
	 * 음수라서 계속 앞으로 달린 차가 반대 방향 링크에 붙으면 점마다 벌점이 쌓인다.
	 */
	private double routeDistance(Layer before, int from, Layer now, int to) {
		double moved = now.offset(to) - before.offset(from);
		if (before.link(from) == now.link(to) && moved < 0 && moved >= -BACKWARD_SLACK_METERS) {
			return moved;
		}
		return network.routeDistance(before.link(from), before.offset(from), now.link(to), now.offset(to));
	}

	private static double seconds(Layer before, Layer now) {
		return (now.tsMs() - before.tsMs()) / 1000.0;
	}

	/** 두 방위각의 차이 (0~180도). 350도와 10도의 차이는 20도다. */
	private static double angleBetween(double a, double b) {
		double difference = Math.abs(a - b) % 360;
		return difference > 180 ? 360 - difference : difference;
	}

	private static double square(double value) {
		return value * value;
	}
}
