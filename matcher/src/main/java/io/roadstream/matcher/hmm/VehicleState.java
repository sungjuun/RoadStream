package io.roadstream.matcher.hmm;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** 차량 한 대의 매칭 상태. 이것만 있으면 어디서든 이어서 매칭할 수 있다. */
public final class VehicleState {

	/** 지금까지 받은 점 중 가장 늦은 측정 시각. */
	long latestTsMs = Long.MIN_VALUE;

	/** 확정을 기다리는 점들(시간 순서). 맨 앞 하나는 다음 점과 잇기 위해 남겨 둔, 이미 확정한 점일 수 있다. */
	final List<Layer> layers = new ArrayList<>();

	/** 맨 앞 층이 이미 확정한 점인가. */
	boolean firstDecided;

	/** 마지막 층의 후보마다, 거기까지 온 가장 그럴듯한 경로의 점수. */
	double[] scores = new double[0];

	/** 확정한 경로: 측정 시각 → 링크 번호. 늦게 온 점을 붙이고 중복을 알아보는 데 쓴다. */
	final TreeMap<Long, Integer> path = new TreeMap<>();

	/** 그 시각의 경로가 확정되기를 기다리는 늦은 점들. */
	final List<LatePoint> waiting = new ArrayList<>();

	/** 확정을 기다리는 점이 하나도 없는가. */
	public boolean isSettled() {
		return waiting.isEmpty() && undecidedLayers() == 0;
	}

	public long latestTsMs() {
		return latestTsMs;
	}

	int undecidedLayers() {
		return layers.size() - (firstDecided ? 1 : 0);
	}

	/** 측정 시각이 tsMs 에서 toleranceMs 안쪽인 점을 이미 받았는가. */
	boolean hasSeenNear(long tsMs, long toleranceMs) {
		return !path.subMap(tsMs - toleranceMs, false, tsMs + toleranceMs, false).isEmpty()
				|| layers.stream().anyMatch(l -> Math.abs(l.tsMs() - tsMs) < toleranceMs)
				|| waiting.stream().anyMatch(w -> Math.abs(w.tsMs() - tsMs) < toleranceMs);
	}
}
