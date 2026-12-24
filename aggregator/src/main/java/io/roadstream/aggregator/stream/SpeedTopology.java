package io.roadstream.aggregator.stream;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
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
import org.apache.kafka.streams.kstream.Repartitioned;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorSupplier;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.StoreBuilder;
import org.apache.kafka.streams.state.Stores;

import io.roadstream.aggregator.metrics.AggregateMetrics;
import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.speed.SpeedEstimator;
import io.roadstream.aggregator.speed.SpeedTotal;

/**
 * 처리 흐름: 매칭 결과 토픽 → 링크별로 다시 나누기 → 5분 집계 → 대표속도 토픽.
 *
 * <p>매칭 결과는 차량별로 나뉘어 있어 한 링크를 지난 차들이 여러 파티션에 흩어져 있다. 한 링크의 점을 한곳에서 더하려면
 * 키를 link_id 로 바꿔 중간 토픽에 다시 써야 한다(셔플). 같은 키는 언제나 같은 파티션으로 가기 때문이다.
 *
 * <p>합계는 메모리에 두고 Kafka 의 변경 기록 토픽(changelog)에 백업한다. 재시작하면 그 토픽을 읽어 되살린다.
 */
public final class SpeedTopology implements ProcessorSupplier<String, MatchedGps, String, LinkSpeed> {

	static final String STORE = "speed-total";

	/** 변경 기록은 마지막 합계만 필요하다. 기본 조각(1GB)이면 거의 정리되지 않아 되살릴 때 옛 값까지 읽으므로 작게 자른다. */
	private static final Map<String, String> CHANGELOG_CONFIG = Map.of(
			TopicConfig.SEGMENT_BYTES_CONFIG, String.valueOf(16 * 1024 * 1024),
			TopicConfig.MIN_CLEANABLE_DIRTY_RATIO_CONFIG, "0.1",
			TopicConfig.DELETE_RETENTION_MS_CONFIG, "60000");

	private static final Serde<LinkWindow> WINDOW = Serdes.serdeFrom(
			(topic, window) -> {
				byte[] linkId = window.linkId().getBytes(StandardCharsets.UTF_8);
				return ByteBuffer.allocate(Long.BYTES + linkId.length).putLong(window.startMs()).put(linkId).array();
			},
			(topic, bytes) -> {
				ByteBuffer in = ByteBuffer.wrap(bytes);
				long startMs = in.getLong();
				return new LinkWindow(StandardCharsets.UTF_8.decode(in).toString(), startMs);
			});

	private static final Serde<SpeedTotal> TOTAL = Serdes.serdeFrom(
			(topic, total) -> total == null ? null : total.toBytes(),
			(topic, bytes) -> bytes == null ? null : SpeedTotal.fromBytes(bytes));

	private final Duration publishDelay;
	private final Duration correctionLimit;
	private final SpeedEstimator estimator;
	private final AggregateMetrics metrics;

	public SpeedTopology(Duration publishDelay, Duration correctionLimit, SpeedEstimator estimator, AggregateMetrics metrics) {
		this.publishDelay = publishDelay;
		this.correctionLimit = correctionLimit;
		this.estimator = estimator;
		this.metrics = metrics;
	}

	/** @param partitions 링크별로 다시 나눌 때의 파티션 수. 집계를 동시에 돌릴 수 있는 최대 개수다 */
	public void addTo(StreamsBuilder builder, String matchedTopic, String speedTopic, int partitions) {
		Serde<MatchedGps> gps = JsonSerde.of(MatchedGps.class);
		builder.stream(matchedTopic, Consumed.with(Serdes.String(), gps))
				.selectKey((vehicleId, point) -> point.linkId(), Named.as("key-by-link"))
				.repartition(Repartitioned.with(Serdes.String(), gps).withName("by-link").withNumberOfPartitions(partitions))
				.process(this, Named.as("five-minute-speed"))
				.to(speedTopic, Produced.with(Serdes.String(), JsonSerde.of(LinkSpeed.class)));
	}

	@Override
	public Processor<String, MatchedGps, String, LinkSpeed> get() {
		return new SpeedProcessor(STORE, estimator, metrics, publishDelay, correctionLimit);
	}

	@Override
	public Set<StoreBuilder<?>> stores() {
		StoreBuilder<KeyValueStore<LinkWindow, SpeedTotal>> store = Stores
				.keyValueStoreBuilder(Stores.inMemoryKeyValueStore(STORE), WINDOW, TOTAL)
				.withCachingEnabled() // 커밋 사이에 여러 번 바뀐 합계는 마지막 것만 백업한다
				.withLoggingEnabled(CHANGELOG_CONFIG);
		return Set.of(store);
	}
}
