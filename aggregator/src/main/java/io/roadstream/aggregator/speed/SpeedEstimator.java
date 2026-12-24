package io.roadstream.aggregator.speed;

import java.util.function.Function;

/**
 * 공개할 대표속도를 낸다. 점이 적은 구간은 <b>신호에 서 있던 시간만</b> 같은 링크의 앞 30분에서 빌려 온다 (ADR 0026).
 *
 * <p>차가 1km 를 가는 시간은 달린 시간과 서 있던 시간의 합이다. 점 하나가 1초이고 속도의 합이 곧 달린 거리라서, 두 시간 모두
 * (점 수 ÷ 속도 합)으로 나온다. 5분에 한두 대만 지나가면 서 있던 시간은 그 차가 신호에 걸렸느냐에 따라 0초도 되고 60초도 된다.
 * 그래서 이 시간만 앞 구간의 점을 모자란 만큼 더해 고르게 한다.
 *
 * <p>달린 시간은 빌리지 않는다. 길이 막히면 달리는 속도부터 떨어지므로, 그것까지 섞으면 막힌 길을 한동안 막히지 않았다고 내보낸다.
 *
 * <p>모든 차가 GPS 를 보낸다면 잰 값이 곧 참값이라 빌릴 까닭이 없다. 그래서 GPS 를 보내는 차의 비율만큼은 잰 값을, 나머지는 빌려 낸
 * 값을 쓴다 (ADR 0027).
 */
public final class SpeedEstimator {

	/** 앞 구간을 몇 개까지 보는가 (30분). */
	public static final int LOOK_BACK = 6;

	/** 점이 이만큼 있으면 빌리지 않는다. */
	private static final int ENOUGH_POINTS = 180;

	/** 앞 구간은 한 칸 멀어질 때마다 이만큼으로 줄여 친다. */
	private static final double FADE = 0.8;

	private final double probeShare;

	/** @param probeShare 도로 위의 차 가운데 GPS 를 보내는 차의 비율. 0 보다 크고 1 이하 */
	public SpeedEstimator(double probeShare) {
		if (!(probeShare > 0 && probeShare <= 1)) {
			throw new IllegalArgumentException("GPS 를 보내는 차의 비율은 0 보다 크고 1 이하여야 한다: " + probeShare);
		}
		this.probeShare = probeShare;
	}

	/** 앞 구간에서 빌려 오는가. 그렇다면 앞 구간이 바뀔 때 이 구간의 값도 달라진다. */
	public boolean borrows(SpeedTotal total) {
		return probeShare < 1 && total.points() < ENOUGH_POINTS;
	}

	/**
	 * 공개할 대표속도 (km/h, 소수 첫째 자리).
	 *
	 * @param totals 구간의 합계를 찾아 준다. 점이 하나도 없던 구간이면 null
	 */
	public double speedKmh(LinkWindow window, Function<LinkWindow, SpeedTotal> totals) {
		SpeedTotal total = totals.apply(window);
		if (!borrows(total)) {
			return total.speedKmh();
		}
		double distance = 0; // 앞 구간들의 속도 합, 점 수, 선 점 수
		double points = 0;
		double stopped = 0;
		double weight = 1;
		for (int i = 1; i <= LOOK_BACK; i++) {
			weight *= FADE;
			SpeedTotal before = totals.apply(window.before(i));
			if (before != null) {
				distance += weight * before.speedSumKmh();
				points += weight * before.points();
				stopped += weight * before.stopped();
			}
		}
		if (points == 0) {
			return total.speedKmh();
		}
		double part = Math.min(1, (ENOUGH_POINTS - total.points()) / points); // 앞 구간의 점 가운데 모자란 만큼만 쓴다
		double borrowed = borrow(total, part * distance, part * points, part * stopped);
		double measured = total.speedSumKmh() / total.points();
		return Math.round(10 * (probeShare * measured + (1 - probeShare) * borrowed)) / 10.0;
	}

	/** 서 있던 시간을 앞 구간에서 빌려 낸 속도 (km/h). */
	private static double borrow(SpeedTotal total, double distance, double points, double stopped) {
		int moving = total.points() - total.stopped();
		if (moving == 0) { // 이번에는 서 있는 모습만 보여 달린 시간을 알 수 없다. 앞 구간을 통째로 빌린다
			return (total.speedSumKmh() + distance) / (total.points() + points);
		}
		double movingTime = moving / total.speedSumKmh();
		double stoppedTime = (total.stopped() + stopped) / (total.speedSumKmh() + distance);
		return 1 / (movingTime + stoppedTime);
	}
}
