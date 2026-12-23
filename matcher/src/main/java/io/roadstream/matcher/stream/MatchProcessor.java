package io.roadstream.matcher.stream;

import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.processor.PunctuationType;
import org.apache.kafka.streams.processor.api.ContextualProcessor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.KeyValueStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.roadstream.matcher.hmm.MatchedPoint;
import io.roadstream.matcher.hmm.VehicleMatcher;
import io.roadstream.matcher.hmm.VehicleState;
import io.roadstream.matcher.metrics.MatchMetrics;
import io.roadstream.matcher.network.RoadNetwork;

/**
 * 점이 올 때마다 그 차량의 상태를 꺼내 매칭하고 다시 넣는다. 파티션마다 하나씩 만들어지고 한 스레드만 쓴다.
 *
 * <p>차량이 조용해지면 점이 오지 않아 남은 점을 확정할 계기가 없으므로, 주기적으로 살펴보고 마무리한다.
 * 이때 스트림 시각(지금까지 본 측정 시각의 최댓값)이 아니라 실제 시계를 쓴다. 스트림 시각을 쓰면 시계가 빠른
 * 단말 하나 때문에 같은 파티션의 다른 차량이 모두 일찍 마무리된다.
 */
final class MatchProcessor extends ContextualProcessor<String, RawGps, String, MatchedGps> {

	private static final Logger log = LoggerFactory.getLogger(MatchProcessor.class);
	private static final Duration CHECK_INTERVAL = Duration.ofSeconds(10);

	private final String storeName;
	private final RoadNetwork network;
	private final VehicleMatcher matcher;
	private final MatchMetrics metrics;
	private final long silenceMs;
	private final long forgetMs;
	private final Map<String, Long> lastArrivalMs = new HashMap<>(); // 차량마다 마지막으로 점을 받은 실제 시각
	private KeyValueStore<String, VehicleState> states;

	/**
	 * @param silence 이만큼 점이 오지 않으면 남은 점을 마저 확정한다
	 * @param forget  이만큼 점이 오지 않으면 상태를 지운다
	 */
	MatchProcessor(String storeName, RoadNetwork network, VehicleMatcher matcher, MatchMetrics metrics, Duration silence,
			Duration forget) {
		this.storeName = storeName;
		this.network = network;
		this.matcher = matcher;
		this.metrics = metrics;
		this.silenceMs = silence.toMillis();
		this.forgetMs = forget.toMillis();
	}

	@Override
	public void init(ProcessorContext<String, MatchedGps> context) {
		super.init(context);
		states = context.getStateStore(storeName);
		restoreLastArrivals();
		context.schedule(CHECK_INTERVAL, PunctuationType.WALL_CLOCK_TIME, this::settleSilentVehicles);
	}

	/**
	 * 재시작 직후에는 차량마다 언제 마지막 점을 받았는지 모른다. 지금 받은 것으로 치고 다시 기다린다.
	 * 멈춰 있던 동안을 침묵으로 세면, 밀린 점을 읽기도 전에 모든 차량을 마무리해 버린다.
	 */
	private void restoreLastArrivals() {
		long now = context().currentSystemTimeMs();
		int unusable = 0;
		try (KeyValueIterator<String, VehicleState> all = states.all()) {
			while (all.hasNext()) {
				KeyValue<String, VehicleState> entry = all.next();
				lastArrivalMs.put(entry.key, now);
				unusable += entry.value == null ? 1 : 0;
			}
		}
		metrics.vehiclesChanged(lastArrivalMs.size());
		if (unusable > 0) {
			log.warn("도로망이나 상태 형식이 바뀌어 차량 {}대의 상태를 버리고 새로 시작한다", unusable);
		}
	}

	@Override
	public void process(Record<String, RawGps> record) {
		metrics.received();
		String vehicleId = record.key();
		VehicleState state = states.get(vehicleId);
		if (state == null) {
			state = new VehicleState();
		}
		send(vehicleId, matcher.add(state, record.value().toPoint()));
		states.put(vehicleId, state);
		if (lastArrivalMs.put(vehicleId, context().currentSystemTimeMs()) == null) {
			metrics.vehiclesChanged(1);
		}
	}

	private void settleSilentVehicles(long now) {
		for (Iterator<Map.Entry<String, Long>> it = lastArrivalMs.entrySet().iterator(); it.hasNext();) {
			Map.Entry<String, Long> vehicle = it.next();
			long silentMs = now - vehicle.getValue();
			if (silentMs < silenceMs) {
				continue;
			}
			VehicleState state = states.get(vehicle.getKey());
			if (state != null && !state.isSettled()) {
				send(vehicle.getKey(), matcher.flush(state));
				states.put(vehicle.getKey(), state);
			}
			if (silentMs >= forgetMs) {
				states.delete(vehicle.getKey());
				it.remove();
				metrics.vehiclesChanged(-1);
			}
		}
	}

	private void send(String vehicleId, List<MatchedPoint> points) {
		long now = context().currentSystemTimeMs();
		for (MatchedPoint point : points) {
			MatchedGps matched = new MatchedGps(MatchedGps.SCHEMA_VERSION, vehicleId, point.tsMs(),
					network.link(point.link()).id(), roundToDecimeter(point.offset()), roundToDecimeter(point.distance()),
					point.speedKmh(), point.late(), now);
			context().forward(new Record<>(vehicleId, matched, point.tsMs())); // 레코드 타임스탬프 = 측정 시각
			metrics.matched(point.late(), now - point.tsMs(), point.distance());
		}
	}

	/** GPS 오차가 수 m 라서 그보다 작은 자리는 의미가 없다. */
	private static double roundToDecimeter(double meters) {
		return Math.round(meters * 10) / 10.0;
	}

	@Override
	public void close() {
		metrics.vehiclesChanged(-lastArrivalMs.size()); // 파티션이 다른 인스턴스로 옮겨 갔다
		lastArrivalMs.clear();
	}
}
