package io.roadstream.matcher.eval;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import io.roadstream.matcher.eval.Dataset.Observation;
import io.roadstream.matcher.network.RoadLink;
import io.roadstream.matcher.network.RoadNetwork;

/**
 * 맵매칭 결과를 정답과 대조한 값. 모두 0~100(%).
 *
 * @param all       정답 링크를 맞힌 점의 비율. 매칭하지 못한 점은 틀린 것으로 센다
 * @param moving    실제로 달리던 점(5km/h 이상)만
 * @param stopped   실제로 서 있던 점(5km/h 미만)만
 * @param opposite  같은 도로의 반대 방향 링크로 잘못 붙인 비율. 상행·하행 속도가 섞이므로 가장 해로운 오류다
 * @param boundary  링크 경계에서 30m 안에 있던 점을 바로 이어진 링크로 붙인 것까지 맞다고 볼 때의 정확도
 * @param falsePass 지나갔다고 했지만 실제로는 지나지 않은 링크의 비율
 * @param missed    실제로 지나갔는데 한 점도 붙지 않은 링크의 비율
 */
public record Accuracy(double all, double moving, double stopped, double opposite, double boundary, double falsePass,
		double missed) {

	public static final int UNMATCHED = -1;

	static final double MOVING_KMH = 5;
	static final double BOUNDARY_METERS = 30;
	private static final long PASS_TOLERANCE_MS = 15_000; // 경계에서 링크를 조금 일찍·늦게 바꾼 것은 봐준다

	/** 한 링크에 연속으로 머문 구간. */
	private record Pass(int link, long fromMs, long toMs) {

		boolean matches(Pass other) {
			return link == other.link && fromMs - PASS_TOLERANCE_MS <= other.toMs && other.fromMs <= toMs + PASS_TOLERANCE_MS;
		}
	}

	/** @param matched 관측마다 붙인 링크 번호. 붙이지 못했으면 {@link #UNMATCHED} */
	public static Accuracy of(Dataset data, RoadNetwork network, int[] matched) {
		List<Observation> all = data.observations();
		int[] opposite = oppositeLinks(network);
		IntPredicate correct = i -> matched[i] == all.get(i).trueLink();
		IntPredicate moving = i -> all.get(i).trueSpeedKmh() >= MOVING_KMH;

		int passes = 0;
		int falsePasses = 0;
		int truePasses = 0;
		int missedPasses = 0;
		for (List<Integer> vehicle : byVehicle(all).values()) {
			List<Pass> actual = passes(vehicle, all, i -> all.get(i).trueLink());
			List<Pass> found = passes(vehicle.stream().filter(i -> matched[i] != UNMATCHED).toList(), all, i -> matched[i]);
			passes += found.size();
			falsePasses += (int) found.stream().filter(p -> actual.stream().noneMatch(p::matches)).count();
			truePasses += actual.size();
			missedPasses += (int) actual.stream().filter(p -> found.stream().noneMatch(p::matches)).count();
		}
		return new Accuracy(
				percent(all.size(), i -> true, correct),
				percent(all.size(), moving, correct),
				percent(all.size(), moving.negate(), correct),
				percent(all.size(), i -> true, i -> matched[i] != UNMATCHED && matched[i] == opposite[all.get(i).trueLink()]),
				percent(all.size(), i -> true, i -> correct.test(i) || isNeighborNearBoundary(network, all.get(i), matched[i])),
				100.0 * falsePasses / Math.max(1, passes),
				100.0 * missedPasses / Math.max(1, truePasses));
	}

	/** among 인 점 중 condition 인 점의 비율(%). */
	static double percent(int size, IntPredicate among, IntPredicate condition) {
		long total = IntStream.range(0, size).filter(among).count();
		return total == 0 ? Double.NaN : 100.0 * IntStream.range(0, size).filter(among).filter(condition).count() / total;
	}

	private static boolean isNeighborNearBoundary(RoadNetwork network, Observation truth, int matched) {
		if (matched == UNMATCHED) {
			return false;
		}
		RoadLink actual = network.link(truth.trueLink());
		RoadLink found = network.link(matched);
		boolean neighbor = found.fromNode() == actual.toNode() || found.toNode() == actual.fromNode();
		return neighbor && Math.min(truth.trueOffset(), actual.length() - truth.trueOffset()) < BOUNDARY_METERS;
	}

	private static Map<String, List<Integer>> byVehicle(List<Observation> all) {
		return IntStream.range(0, all.size()).boxed()
				.sorted(Comparator.comparingLong(i -> all.get(i).gps().tsMs()))
				.collect(Collectors.groupingBy(i -> all.get(i).vehicleId()));
	}

	private static List<Pass> passes(List<Integer> inTimeOrder, List<Observation> all, IntUnaryOperator linkOf) {
		List<Pass> passes = new ArrayList<>();
		for (int i : inTimeOrder) {
			int link = linkOf.applyAsInt(i);
			long ts = all.get(i).gps().tsMs();
			Pass last = passes.isEmpty() ? null : passes.get(passes.size() - 1);
			if (last != null && last.link == link) {
				passes.set(passes.size() - 1, new Pass(link, last.fromMs, ts));
			} else {
				passes.add(new Pass(link, ts, ts));
			}
		}
		return passes;
	}

	/** 링크마다 같은 도로의 반대 방향 링크 번호. 일방통행이면 {@link #UNMATCHED}. */
	static int[] oppositeLinks(RoadNetwork network) {
		int[] opposite = new int[network.links().size()];
		Arrays.fill(opposite, UNMATCHED);
		for (RoadLink a : network.links()) {
			for (RoadLink b : network.links()) {
				// 양 끝 노드가 서로 바뀌고 길이까지 같으면 같은 도로다. 길이를 안 보면 두 교차로를 잇는 다른 길과 섞인다
				if (a.fromNode() == b.toNode() && a.toNode() == b.fromNode() && Math.abs(a.length() - b.length()) < 0.001) {
					opposite[a.index()] = b.index();
				}
			}
		}
		return opposite;
	}
}
