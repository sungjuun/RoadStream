package io.roadstream.aggregator.metrics;

import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * 5분 집계 지표. /actuator/prometheus 로 노출된다.
 *
 * <ul>
 * <li>roadstream_aggregate_points_total: 합계에 더한 점
 * <li>roadstream_aggregate_too_late_total: 고칠 수 있는 기한(1시간)을 넘겨 버린 점
 * <li>roadstream_aggregate_published_total{correction}: 공개한 값. correction 이 true 면 이 구간이나 앞 구간에 늦은 점이 더해져 고친 값이다
 * <li>roadstream_aggregate_publish_delay_ms: 구간이 끝나고 처음 공개할 때까지 걸린 시간
 * <li>roadstream_aggregate_windows: 합계를 들고 있는 링크×구간 수
 * </ul>
 */
@Component
public class AggregateMetrics {

	private final Counter points;
	private final Counter tooLate;
	private final Counter published;
	private final Counter corrected;
	private final DistributionSummary publishDelay;
	private final AtomicInteger windows = new AtomicInteger();

	public AggregateMetrics(MeterRegistry registry) {
		this.points = Counter.builder("roadstream.aggregate.points").description("합계에 더한 점 수").register(registry);
		this.tooLate = Counter.builder("roadstream.aggregate.too.late").description("너무 늦어 버린 점 수").register(registry);
		this.published = published(registry, false);
		this.corrected = published(registry, true);
		this.publishDelay = DistributionSummary.builder("roadstream.aggregate.publish.delay").baseUnit("ms")
				.description("구간이 끝나고 처음 공개할 때까지 걸린 시간").publishPercentiles(0.5, 0.99).register(registry);
		registry.gauge("roadstream.aggregate.windows", windows);
	}

	private static Counter published(MeterRegistry registry, boolean correction) {
		return Counter.builder("roadstream.aggregate.published").description("공개한 대표속도 수")
				.tag("correction", String.valueOf(correction)).register(registry);
	}

	public void added() {
		points.increment();
	}

	public void tooLate() {
		tooLate.increment();
	}

	/** @param delayMs 구간이 끝나고 지난 시간 */
	public void published(long delayMs) {
		published.increment();
		publishDelay.record(delayMs);
	}

	public void corrected() {
		corrected.increment();
	}

	public void windowsChanged(int difference) {
		windows.addAndGet(difference);
	}
}
