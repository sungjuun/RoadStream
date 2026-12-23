package io.roadstream.aggregator.stream;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.processor.PunctuationType;
import org.apache.kafka.streams.processor.api.ContextualProcessor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.KeyValueStore;

import io.roadstream.aggregator.metrics.AggregateMetrics;
import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.speed.SpeedTotal;

/**
 * 점이 올 때마다 그 링크, 그 5분 구간의 합계에 더하고, 5초마다 공개할 때가 된 값을 내보낸다.
 * 링크 파티션마다 하나씩 만들어지고 한 스레드만 쓴다.
 *
 * <p>시계를 두 가지 쓴다.
 * <ul>
 * <li>공개는 <b>실제 시계</b>로 정한다. 스트림 시각(지금까지 본 측정 시각의 최댓값)을 쓰면 시계가 1분 빠른 단말 하나 때문에
 * 구간이 1분 일찍 닫히고, 밤에 차가 끊기면 다음 점이 올 때까지 마지막 구간이 공개되지 않는다.
 * <li>지난 구간을 지우는 것은 <b>스트림 시각</b>으로 정한다. 실제 시계를 쓰면 몇 시간 멈췄다가 밀린 점을 따라잡을 때,
 * 한창 모으는 중인 구간을 오래됐다고 지워 버린다. 그 뒤에 온 점은 0부터 다시 세어, 모자란 값이 맞는 값을 덮어쓴다.
 * </ul>
 */
final class SpeedProcessor extends ContextualProcessor<String, MatchedGps, String, LinkSpeed> {

	private static final Duration CHECK_INTERVAL = Duration.ofSeconds(5);

	private final String storeName;
	private final AggregateMetrics metrics;
	private final long publishDelayMs;
	private final long correctionLimitMs;
	private KeyValueStore<LinkWindow, SpeedTotal> totals;
	private int windows; // 들고 있는 구간 수 (지표용)

	/**
	 * @param publishDelay    구간이 끝나고 이만큼 지나면 공개한다
	 * @param correctionLimit 구간이 끝나고 이만큼 지나면 더는 고치지 않고 지운다
	 */
	SpeedProcessor(String storeName, AggregateMetrics metrics, Duration publishDelay, Duration correctionLimit) {
		this.storeName = storeName;
		this.metrics = metrics;
		this.publishDelayMs = publishDelay.toMillis();
		this.correctionLimitMs = correctionLimit.toMillis();
	}

	@Override
	public void init(ProcessorContext<String, LinkSpeed> context) {
		super.init(context);
		totals = context.getStateStore(storeName);
		context.schedule(CHECK_INTERVAL, PunctuationType.WALL_CLOCK_TIME, this::publish);
	}

	@Override
	public void process(Record<String, MatchedGps> record) {
		LinkWindow window = LinkWindow.at(record.key(), record.timestamp());
		if (isClosed(window)) {
			metrics.tooLate(); // 지운 합계를 새로 만들면 점 하나짜리 값이 맞는 값을 덮어쓴다
			return;
		}
		SpeedTotal total = totals.get(window);
		if (total == null) {
			total = new SpeedTotal();
		}
		total.add(record.value().vehicleId(), record.value().speedKmh());
		totals.put(window, total);
		metrics.added();
	}

	/** 더는 고치지 않는 구간인가. */
	private boolean isClosed(LinkWindow window) {
		return window.endMs() + correctionLimitMs <= context().currentStreamTimeMs();
	}

	/**
	 * 공개할 때가 된 구간 중 새 점이 더해진 것을 내보낸다. 이미 공개한 구간이면 고친 값이 다시 나간다.
	 * 지우기는 내보낸 다음에 한다. 밀린 점을 따라잡을 때는 5초 사이에 측정 시각이 한 시간 넘게 흐르기도 해서,
	 * 순서를 바꾸면 한 번도 공개하지 못한 구간이 사라진다.
	 */
	private void publish(long now) {
		int seen = 0;
		for (KeyValue<LinkWindow, SpeedTotal> entry : all()) {
			LinkWindow window = entry.key;
			SpeedTotal total = entry.value;
			if (total != null && total.hasNewPoints() && now >= window.endMs() + publishDelayMs) {
				send(window, total, now);
			}
			if (total == null || isClosed(window)) { // null: 형식이 바뀌어 읽을 수 없는 옛 합계
				totals.delete(window);
			} else {
				seen++;
			}
		}
		metrics.windowsChanged(seen - windows);
		windows = seen;
	}

	private void send(LinkWindow window, SpeedTotal total, long now) {
		context().forward(new Record<>(window.linkId(), LinkSpeed.of(window, total, now), window.startMs()));
		if (total.wasPublished()) {
			metrics.corrected();
		} else {
			metrics.published(now - window.endMs());
		}
		total.markPublished();
		totals.put(window, total);
	}

	/** 들고 있는 합계 전부. 링크마다 한 시간 남짓한 구간만 있어 5초마다 모두 훑어도 가볍다. */
	private List<KeyValue<LinkWindow, SpeedTotal>> all() {
		List<KeyValue<LinkWindow, SpeedTotal>> entries = new ArrayList<>();
		try (KeyValueIterator<LinkWindow, SpeedTotal> all = totals.all()) {
			all.forEachRemaining(entries::add);
		}
		return entries;
	}

	@Override
	public void close() {
		metrics.windowsChanged(-windows); // 파티션이 다른 인스턴스로 옮겨 갔다
		windows = 0;
	}
}
