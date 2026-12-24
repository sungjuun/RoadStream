package io.roadstream.aggregator.stream;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.processor.PunctuationType;
import org.apache.kafka.streams.processor.api.ContextualProcessor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.KeyValueStore;

import io.roadstream.aggregator.metrics.AggregateMetrics;
import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.speed.SpeedEstimator;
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
	private static final long LOOK_BACK_MS = SpeedEstimator.LOOK_BACK * LinkWindow.SIZE_MS;

	private final String storeName;
	private final SpeedEstimator estimator;
	private final AggregateMetrics metrics;
	private final long publishDelayMs;
	private final long correctionLimitMs;
	private KeyValueStore<LinkWindow, SpeedTotal> totals;
	private int windows; // 들고 있는 구간 수 (지표용)

	/**
	 * @param publishDelay    구간이 끝나고 이만큼 지나면 공개한다
	 * @param correctionLimit 구간이 끝나고 이만큼 지나면 늦은 점을 더는 받지 않는다
	 */
	SpeedProcessor(String storeName, SpeedEstimator estimator, AggregateMetrics metrics, Duration publishDelay, Duration correctionLimit) {
		this.storeName = storeName;
		this.estimator = estimator;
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
			metrics.tooLate(); // 이미 지운 합계일 수 있다. 새로 만들면 점 하나짜리 값이 맞는 값을 덮어쓴다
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

	/** 늦은 점을 더는 받지 않는 구간인가. */
	private boolean isClosed(LinkWindow window) {
		return window.endMs() + correctionLimitMs <= context().currentStreamTimeMs();
	}

	/** 합계를 쓸 일이 없는 구간인가. 닫힌 뒤에도 30분 동안은 뒤 구간이 빌려 갈 수 있다. */
	private boolean isUnused(LinkWindow window) {
		return window.endMs() + LOOK_BACK_MS + correctionLimitMs <= context().currentStreamTimeMs();
	}

	/**
	 * 공개할 때가 된 구간 중 값이 달라질 수 있는 것을 내보낸다. 이미 공개한 구간이면 고친 값이 다시 나간다.
	 * <ul>
	 * <li>새 점이 더해진 구간
	 * <li>새 점이 더해진 앞 구간에서 빌려 오는 구간. 다시 내지 않으면 언제 확인했느냐에 따라 마지막 값이 달라진다 (ADR 0028)
	 * </ul>
	 *
	 * <p>지우기는 모두 내보낸 다음에 한다. 밀린 점을 따라잡을 때는 5초 사이에 측정 시각이 한 시간 넘게 흐르기도 해서,
	 * 순서를 바꾸면 한 번도 공개하지 못한 구간이나 뒤 구간이 빌려 갈 합계가 사라진다.
	 */
	private void publish(long now) {
		Map<LinkWindow, SpeedTotal> all = all();
		List<LinkWindow> due = all.keySet().stream().filter(window -> now >= window.endMs() + publishDelayMs).toList();
		Set<LinkWindow> changed = due.stream().filter(window -> all.get(window).hasNewPoints()).collect(Collectors.toSet());
		for (LinkWindow window : due) {
			if (changed.contains(window) || borrowsFrom(changed, window, all.get(window))) {
				send(window, all, now);
			}
		}
		List<LinkWindow> unused = all.keySet().stream().filter(this::isUnused).toList();
		unused.forEach(totals::delete);
		int kept = all.size() - unused.size();
		metrics.windowsChanged(kept - windows);
		windows = kept;
	}

	private boolean borrowsFrom(Set<LinkWindow> changed, LinkWindow window, SpeedTotal total) {
		return estimator.borrows(total) && IntStream.rangeClosed(1, SpeedEstimator.LOOK_BACK).anyMatch(i -> changed.contains(window.before(i)));
	}

	private void send(LinkWindow window, Map<LinkWindow, SpeedTotal> all, long now) {
		SpeedTotal total = all.get(window);
		LinkSpeed speed = LinkSpeed.of(window, total, estimator.speedKmh(window, all::get), now);
		context().forward(new Record<>(window.linkId(), speed, window.startMs()));
		if (total.wasPublished()) {
			metrics.corrected();
		} else {
			metrics.published(now - window.endMs());
		}
		if (total.hasNewPoints()) {
			total.markPublished();
			totals.put(window, total);
		}
	}

	/** 들고 있는 합계 전부. 링크마다 한 시간 반 남짓한 구간만 있어 5초마다 모두 훑어도 가볍다. */
	private Map<LinkWindow, SpeedTotal> all() {
		Map<LinkWindow, SpeedTotal> readable = new LinkedHashMap<>();
		List<LinkWindow> unreadable = new ArrayList<>(); // 형식이 바뀌기 전의 옛 합계
		try (KeyValueIterator<LinkWindow, SpeedTotal> all = totals.all()) {
			while (all.hasNext()) {
				KeyValue<LinkWindow, SpeedTotal> entry = all.next();
				if (entry.value == null) {
					unreadable.add(entry.key);
				} else {
					readable.put(entry.key, entry.value);
				}
			}
		}
		unreadable.forEach(totals::delete);
		return readable;
	}

	@Override
	public void close() {
		metrics.windowsChanged(-windows); // 파티션이 다른 인스턴스로 옮겨 갔다
		windows = 0;
	}
}
