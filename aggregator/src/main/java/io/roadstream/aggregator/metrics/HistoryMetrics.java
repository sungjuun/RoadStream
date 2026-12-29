package io.roadstream.aggregator.metrics;

import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * 달마다 나눈 이력 표의 지표. /actuator/prometheus 로 노출된다.
 *
 * <ul>
 * <li>roadstream_history_ready_until_seconds: 이때까지의 값을 저장할 표가 있다. 한 번도 확인하지 못했으면 비어 있다(NaN)
 * <li>roadstream_history_expired_months: 보존 기간이 지났는데 지우지 못한 달의 수
 * <li>roadstream_history_skipped_total: 보존 기간을 벗어나 저장하지 않은 값
 * </ul>
 */
@Component
public class HistoryMetrics {

	private final Counter skipped;
	private final AtomicInteger expired = new AtomicInteger();
	private volatile double readyUntil = Double.NaN;

	public HistoryMetrics(MeterRegistry registry) {
		this.skipped = Counter.builder("roadstream.history.skipped").description("보존 기간을 벗어나 저장하지 않은 값").register(registry);
		Gauge.builder("roadstream.history.ready.until", () -> readyUntil).baseUnit("seconds")
				.description("이때까지의 값을 저장할 표가 있다").register(registry);
		registry.gauge("roadstream.history.expired.months", expired);
	}

	public void skipped(int count) {
		skipped.increment(count);
	}

	public void readyUntil(long epochSeconds) {
		readyUntil = epochSeconds;
	}

	public void expired(int months) {
		expired.set(months);
	}
}
