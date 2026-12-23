package io.roadstream.matcher.eval;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import io.roadstream.matcher.hmm.HmmParams;
import io.roadstream.matcher.hmm.MatchEvent;
import io.roadstream.matcher.hmm.MatchedPoint;
import io.roadstream.matcher.hmm.VehicleMatcher;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;
import io.roadstream.matcher.hmm.VehicleState;
import io.roadstream.matcher.network.RoadNetwork;

/**
 * 저장해 둔 GPS 를 서버에 도착한 순서대로 맵매칭에 넣은 결과.
 *
 * @param matched 관측마다 붙은 링크 번호
 * @param events  중복·후보 없음·새 궤적 등의 횟수
 */
record HmmRun(int[] matched, Map<MatchEvent, Long> events) {

	static HmmRun of(Dataset data, RoadNetwork network, HmmParams params, Timing timing) {
		Map<MatchEvent, LongAdder> events = new EnumMap<>(MatchEvent.class);
		for (MatchEvent event : MatchEvent.values()) {
			events.put(event, new LongAdder());
		}
		VehicleMatcher matcher = new VehicleMatcher(network, params, timing, event -> events.get(event).increment());
		int[] matched = new int[data.observations().size()];
		Arrays.fill(matched, Accuracy.UNMATCHED);
		// 차량끼리는 서로 영향을 주지 않으므로 차량 단위로 동시에 돌린다
		vehicles(data).parallelStream().forEach(inArrivalOrder -> run(matcher, data, inArrivalOrder, matched));
		return new HmmRun(matched, events.entrySet().stream()
				.collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().sum(), Long::sum, () -> new EnumMap<>(MatchEvent.class))));
	}

	private static List<List<Integer>> vehicles(Dataset data) {
		return List.copyOf(IntStream.range(0, data.observations().size()).boxed()
				.collect(Collectors.groupingBy(i -> data.observations().get(i).vehicleId())).values());
	}

	private static void run(VehicleMatcher matcher, Dataset data, List<Integer> inArrivalOrder, int[] matched) {
		VehicleState state = new VehicleState();
		Map<Long, Integer> observationAt = new HashMap<>();
		Consumer<List<MatchedPoint>> record = points -> points.forEach(p -> matched[observationAt.get(p.tsMs())] = p.link());
		for (int i : inArrivalOrder) {
			observationAt.put(data.observations().get(i).gps().tsMs(), i);
			record.accept(matcher.add(state, data.observations().get(i).gps()));
		}
		record.accept(matcher.flush(state));
	}
}
