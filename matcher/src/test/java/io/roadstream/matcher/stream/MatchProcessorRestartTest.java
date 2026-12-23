package io.roadstream.matcher.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.apache.kafka.streams.processor.api.MockProcessorContext;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.StoreBuilder;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.roadstream.matcher.SampleData;
import io.roadstream.matcher.hmm.HmmParams;
import io.roadstream.matcher.hmm.VehicleMatcher;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;
import io.roadstream.matcher.hmm.VehicleState;
import io.roadstream.matcher.metrics.MatchMetrics;

/** 재시작 직후. 차량 상태는 백업에서 되살아났지만, 마지막 점을 언제 받았는지는 남아 있지 않다. */
class MatchProcessorRestartTest {

	static final long RESTARTED_AT = 1_800_000_000_000L;

	final MatchTopology topology = new MatchTopology(SampleData.NETWORK, Timing.DEFAULT, Duration.ofSeconds(60),
			new MatchMetrics(new SimpleMeterRegistry()));
	final MockProcessorContext<String, MatchedGps> context = new MockProcessorContext<>();

	@Test
	void vehicleThatNeverComesBackIsStillSettledAndForgotten() {
		KeyValueStore<String, VehicleState> states = store();
		states.put("V0001", stateAfter(10));
		context.setCurrentSystemTimeMs(RESTARTED_AT);
		topology.get().init(context);

		passTo(50); // 멈춰 있던 시간은 침묵으로 세지 않고, 다시 뜬 때부터 기다린다
		assertThat(context.forwarded()).isEmpty();

		passTo(60);
		assertThat(context.forwarded()).hasSize(10);

		passTo(240);
		assertThat(states.get("V0001")).isNull();
	}

	private void passTo(int seconds) {
		context.setCurrentSystemTimeMs(RESTARTED_AT + seconds * 1000L);
		context.scheduledPunctuators().forEach(p -> p.getPunctuator().punctuate(RESTARTED_AT + seconds * 1000L));
	}

	private static VehicleState stateAfter(int points) {
		VehicleMatcher matcher = new VehicleMatcher(SampleData.NETWORK, HmmParams.DEFAULT, Timing.DEFAULT, event -> {
		});
		VehicleState state = new VehicleState();
		SampleData.DATA.observations().stream().filter(o -> o.vehicleId().equals("V0001")).limit(points)
				.forEach(o -> matcher.add(state, o.gps()));
		return state;
	}

	@SuppressWarnings("unchecked")
	private KeyValueStore<String, VehicleState> store() {
		StoreBuilder<?> builder = topology.stores().iterator().next().withLoggingDisabled().withCachingDisabled();
		KeyValueStore<String, VehicleState> store = (KeyValueStore<String, VehicleState>) builder.build();
		store.init(context.getStateStoreContext(), store);
		return store;
	}
}
