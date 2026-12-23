package io.roadstream.matcher.stream;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Named;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorSupplier;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.StoreBuilder;
import org.apache.kafka.streams.state.Stores;

import io.roadstream.matcher.hmm.HmmParams;
import io.roadstream.matcher.hmm.VehicleMatcher;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;
import io.roadstream.matcher.hmm.VehicleState;
import io.roadstream.matcher.hmm.VehicleStateCodec;
import io.roadstream.matcher.metrics.MatchMetrics;
import io.roadstream.matcher.network.RoadNetwork;

/**
 * 처리 흐름: 원시 위치 토픽 → 맵매칭 → 매칭 결과 토픽.
 *
 * <p>차량별 상태는 메모리에 두고 Kafka 의 변경 기록 토픽(changelog)에 백업한다. 재시작하거나 다른 인스턴스로 옮겨 가면
 * 그 토픽을 읽어 되살린다. 상태가 차량당 수 KB 로 작아 디스크 저장소(RocksDB)는 필요 없다.
 */
public final class MatchTopology implements ProcessorSupplier<String, RawGps, String, MatchedGps> {

	static final String STORE = "vehicle-state";

	/**
	 * 변경 기록은 차량마다 마지막 상태만 필요한데, Kafka 는 다 쓴 조각(segment)만 정리한다.
	 * 기본값(1GB)이면 거의 정리되지 않아 되살릴 때 옛 상태까지 전부 읽게 되므로 조각을 작게 자른다.
	 */
	private static final Map<String, String> CHANGELOG_CONFIG = Map.of(
			TopicConfig.SEGMENT_BYTES_CONFIG, String.valueOf(16 * 1024 * 1024),
			TopicConfig.MIN_CLEANABLE_DIRTY_RATIO_CONFIG, "0.1",
			TopicConfig.DELETE_RETENTION_MS_CONFIG, "60000");

	private final RoadNetwork network;
	private final Timing timing;
	private final Duration silence;
	private final MatchMetrics metrics;

	public MatchTopology(RoadNetwork network, Timing timing, Duration silence, MatchMetrics metrics) {
		this.network = network;
		this.timing = timing;
		this.silence = silence;
		this.metrics = metrics;
	}

	public void addTo(StreamsBuilder builder, String rawTopic, String matchedTopic) {
		builder.stream(rawTopic, Consumed.with(Serdes.String(), JsonSerde.of(RawGps.class)))
				.process(this, Named.as("hmm"))
				.to(matchedTopic, Produced.with(Serdes.String(), JsonSerde.of(MatchedGps.class)));
	}

	@Override
	public Processor<String, RawGps, String, MatchedGps> get() {
		VehicleMatcher matcher = new VehicleMatcher(network, HmmParams.DEFAULT, timing, metrics::event);
		// 늦은 점을 받아 줄 수 있는 동안은 상태를 남겨 둔다
		return new MatchProcessor(STORE, network, matcher, metrics, silence, silence.plus(timing.lateLimit()));
	}

	@Override
	public Set<StoreBuilder<?>> stores() {
		VehicleStateCodec codec = new VehicleStateCodec(network.fingerprint());
		Serde<VehicleState> serde = Serdes.serdeFrom(
				(topic, state) -> state == null ? null : codec.write(state),
				(topic, bytes) -> bytes == null ? null : codec.read(bytes));
		StoreBuilder<KeyValueStore<String, VehicleState>> store = Stores
				.keyValueStoreBuilder(Stores.inMemoryKeyValueStore(STORE), Serdes.String(), serde)
				.withCachingEnabled() // 커밋 사이에 여러 번 바뀐 상태는 마지막 것만 백업한다
				.withLoggingEnabled(CHANGELOG_CONFIG);
		return Set.of(store);
	}
}
