package io.roadstream.matcher.hmm;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import io.roadstream.matcher.network.Candidate;
import io.roadstream.matcher.network.RoadLink;
import io.roadstream.matcher.network.RoadNetwork;

/**
 * 한 차량의 GPS 점을 도착한 순서대로 받아 링크를 정한다. 알고리즘은 HMM 맵매칭(Newson & Krumm, 2009)이다.
 *
 * <p>점마다 후보 링크를 여러 개 두고, "앞 점까지 가장 그럴듯한 경로"에 새 점을 이어 붙이며 후보마다 최고 점수만 남긴다
 * (비터비 알고리즘). 그래서 모든 경로를 따져 보지 않고도 가장 그럴듯한 경로를 얻는다.
 *
 * <p>실시간이라 끝까지 기다릴 수 없으므로, 점을 잰 뒤 {@link Timing#lag} 만큼 더 지켜보고 그때 가장 그럴듯한 경로로
 * 확정한다. 한 번 확정한 점은 다시 바꾸지 않는다.
 *
 * <p>상태는 전부 {@link VehicleState} 에 있고 이 객체는 상태가 없어 여러 스레드가 함께 써도 된다.
 */
public final class VehicleMatcher {

	/**
	 * @param lag       점을 재고 이만큼 더 지켜본 뒤 확정한다. 길수록 정확하고 늦다
	 * @param maxGap    점 사이가 이보다 벌어지면 이어진 이동으로 보지 않고 새 궤적으로 시작한다
	 * @param lateLimit 이보다 늦게 온 점은 버린다. 이 시간만큼 확정한 경로를 기억한다
	 */
	public record Timing(Duration lag, Duration maxGap, Duration lateLimit) {

		public static final Timing DEFAULT = new Timing(Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofMinutes(3));
	}

	/**
	 * 앞 점에서 이만큼 지나지 않은 점은 중복으로 보고 버린다. 1초에 한 점씩 오는 데이터에는 영향이 없다.
	 * 이 하한이 없으면 고장 난 단말이 점을 쏟아낼 때 상태가 끝없이 커져, 저장에 실패하고 다른 차량까지 멈춘다.
	 */
	private static final long MIN_INTERVAL_MS = 500;

	private final RoadNetwork network;
	private final HmmParams params;
	private final HmmModel model;
	private final long lagMs;
	private final long maxGapMs;
	private final long lateLimitMs;
	private final Consumer<MatchEvent> events;

	public VehicleMatcher(RoadNetwork network, HmmParams params, Timing timing, Consumer<MatchEvent> events) {
		this.network = network;
		this.params = params;
		this.model = new HmmModel(network, params);
		this.lagMs = timing.lag().toMillis();
		this.maxGapMs = timing.maxGap().toMillis();
		this.lateLimitMs = timing.lateLimit().toMillis();
		this.events = events;
	}

	/** 점 하나를 넣는다. 이번에 확정된 점들을 돌려준다(없을 수도, 여러 개일 수도 있다). */
	public List<MatchedPoint> add(VehicleState state, GpsPoint gps) {
		List<MatchedPoint> decided = new ArrayList<>();
		double x = network.projection().x(gps.lon());
		double y = network.projection().y(gps.lat());
		if (gps.tsMs() < state.latestTsMs + MIN_INTERVAL_MS) {
			addLate(state, new LatePoint(gps.tsMs(), x, y, gps.speedKmh()));
		} else {
			state.latestTsMs = gps.tsMs();
			List<Candidate> candidates = network.candidates(x, y, params.candidateRadius());
			if (candidates.isEmpty()) {
				events.accept(MatchEvent.NO_CANDIDATE);
			} else {
				Layer layer = Layer.of(gps.tsMs(), x, y, gps.speedKmh(), candidates);
				double[] emissions = candidates.stream().mapToDouble(c -> model.emission(c, gps)).toArray();
				extend(state, layer, emissions, decided);
			}
		}
		// 후보가 없어 건너뛴 점도 시간이 흘렀다는 뜻이므로, 기다리던 앞 점들은 확정한다
		settle(state, state.latestTsMs - lagMs, decided);
		state.path.headMap(state.latestTsMs - lateLimitMs).clear();
		return decided;
	}

	/**
	 * 더 기다리지 않고 남은 점을 모두 확정한다. 차량이 조용해졌을 때 부른다.
	 * 마지막 층은 남겨 두므로, 차량이 곧 다시 나타나면 끊긴 적이 없는 것처럼 이어서 계산한다.
	 */
	public List<MatchedPoint> flush(VehicleState state) {
		List<MatchedPoint> decided = new ArrayList<>();
		settle(state, Long.MAX_VALUE, decided);
		return decided;
	}

	/** 새 층을 격자에 잇는다. 이을 수 없으면 앞 궤적을 마무리하고 새로 시작한다. */
	private void extend(VehicleState state, Layer layer, double[] emissions, List<MatchedPoint> decided) {
		if (!state.layers.isEmpty()) {
			Layer last = state.layers.get(state.layers.size() - 1);
			if (layer.tsMs() - last.tsMs() > maxGapMs) {
				events.accept(MatchEvent.RESTART_AFTER_GAP);
				endTrack(state, decided);
			} else if (!connect(state, last, layer, emissions)) {
				events.accept(MatchEvent.RESTART_NO_ROUTE);
				endTrack(state, decided);
			}
		}
		if (state.layers.isEmpty()) {
			state.scores = emissions; // 궤적의 첫 점은 앞이 없으니 관측 점수만으로 시작한다
		}
		state.layers.add(layer);
	}

	/** 비터비 한 걸음. 새 후보마다 직전 후보 중 가장 그럴듯한 출발지를 고른다. 어느 쪽으로도 이어지지 않으면 false. */
	private boolean connect(VehicleState state, Layer last, Layer layer, double[] emissions) {
		double expected = model.expectedDistance(last, layer);
		double[] scores = new double[layer.size()];
		double top = Double.NEGATIVE_INFINITY;
		for (int to = 0; to < layer.size(); to++) {
			double best = Double.NEGATIVE_INFINITY;
			for (int from = 0; from < last.size(); from++) {
				double score = state.scores[from] + model.transition(last, from, layer, to, expected);
				if (score > best) {
					best = score;
					layer.previous()[to] = (short) from;
				}
			}
			scores[to] = best + emissions[to];
			top = Math.max(top, scores[to]);
		}
		if (top == Double.NEGATIVE_INFINITY) {
			return false;
		}
		for (int i = 0; i < scores.length; i++) {
			scores[i] -= top; // 비교에는 차이만 중요하다. 계속 더하면 값이 끝없이 작아져 소수점 아래를 잃는다
		}
		state.scores = scores;
		return true;
	}

	private void endTrack(VehicleState state, List<MatchedPoint> decided) {
		decide(state, Long.MAX_VALUE, decided);
		state.layers.clear();
		state.firstDecided = false;
	}

	private void settle(VehicleState state, long untilMs, List<MatchedPoint> decided) {
		decide(state, untilMs, decided);
		attachWaiting(state, untilMs, decided);
	}

	/** untilMs 까지의 점을, 지금 가장 그럴듯한 경로를 거꾸로 따라가며 확정한다. */
	private void decide(VehicleState state, long untilMs, List<MatchedPoint> decided) {
		List<Layer> layers = state.layers;
		int count = 0; // 앞에서부터 확정할 층의 수
		while (count < layers.size() && layers.get(count).tsMs() <= untilMs) {
			count++;
		}
		int first = state.firstDecided ? 1 : 0;
		if (count <= first) {
			return;
		}
		int[] choice = new int[layers.size()];
		choice[choice.length - 1] = indexOfMax(state.scores);
		for (int i = choice.length - 1; i > 0; i--) {
			choice[i - 1] = layers.get(i).previous()[choice[i]];
		}
		for (int i = first; i < count; i++) {
			Layer layer = layers.get(i);
			int c = choice[i];
			state.path.put(layer.tsMs(), layer.link(c));
			decided.add(new MatchedPoint(layer.tsMs(), layer.link(c), layer.offset(c), layer.distance(c), layer.speedKmh(), false));
		}
		int removable = Math.min(count, layers.size() - 1); // 마지막 층은 다음 점과 이어야 하므로 남긴다
		layers.subList(0, removable).clear();
		state.firstDecided = count > removable;
	}

	private void addLate(VehicleState state, LatePoint point) {
		if (point.tsMs() < state.latestTsMs - lateLimitMs) {
			events.accept(MatchEvent.TOO_LATE);
		} else if (state.hasSeenNear(point.tsMs(), MIN_INTERVAL_MS)) {
			events.accept(MatchEvent.DUPLICATE);
		} else {
			state.waiting.add(point);
		}
	}

	/** 그 시각의 경로가 확정된 늦은 점들을 경로에 붙인다. */
	private void attachWaiting(VehicleState state, long untilMs, List<MatchedPoint> decided) {
		for (Iterator<LatePoint> it = state.waiting.iterator(); it.hasNext();) {
			LatePoint point = it.next();
			boolean pathReached = !state.path.isEmpty() && state.path.lastKey() >= point.tsMs();
			// 뒤에 온 점들이 도로에서 멀어 경로에 들어오지 않았으면, 더 기다려도 경로가 여기까지 오지 않는다
			boolean pathWillNotReach = point.tsMs() <= untilMs && state.undecidedLayers() == 0;
			if (pathReached || pathWillNotReach) {
				it.remove();
				attach(state, point, decided);
			}
		}
	}

	/** 바로 앞과 바로 뒤에 지나간 링크 중 이 점에 더 가까운 쪽에 붙인다. 대부분은 앞뒤가 같은 링크다. */
	private void attach(VehicleState state, LatePoint point, List<MatchedPoint> decided) {
		Candidate nearest = null;
		for (Map.Entry<Long, Integer> neighbor : neighbors(state, point.tsMs())) {
			RoadLink link = network.link(neighbor.getValue());
			Candidate candidate = link.project(point.x(), point.y());
			if (candidate.distance() <= params.candidateRadius()
					&& (nearest == null || candidate.distance() < nearest.distance())) {
				nearest = candidate;
			}
		}
		if (nearest == null) {
			events.accept(MatchEvent.NO_CANDIDATE);
			return;
		}
		state.path.put(point.tsMs(), nearest.link());
		decided.add(new MatchedPoint(point.tsMs(), nearest.link(), nearest.offset(), nearest.distance(), point.speedKmh(), true));
	}

	private static List<Map.Entry<Long, Integer>> neighbors(VehicleState state, long tsMs) {
		List<Map.Entry<Long, Integer>> neighbors = new ArrayList<>(2);
		Map.Entry<Long, Integer> before = state.path.floorEntry(tsMs);
		Map.Entry<Long, Integer> after = state.path.ceilingEntry(tsMs);
		if (before != null) {
			neighbors.add(before);
		}
		if (after != null) {
			neighbors.add(after);
		}
		return neighbors;
	}

	private static int indexOfMax(double[] values) {
		int best = 0;
		for (int i = 1; i < values.length; i++) {
			if (values[i] > values[best]) {
				best = i;
			}
		}
		return best;
	}
}
