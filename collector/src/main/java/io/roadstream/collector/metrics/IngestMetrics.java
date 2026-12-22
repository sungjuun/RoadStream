package io.roadstream.collector.metrics;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.roadstream.collector.validation.RejectReason;

/**
 * 수집기 지표. /actuator/prometheus 로 노출되고 4주차 Grafana 대시보드의 재료가 된다.
 *
 * <ul>
 * <li>roadstream_gps_received_total / accepted_total / rejected_total{reason}: 건수
 * <li>roadstream_gps_arrival_delay_ms: 도착 지연(수신 시각 - 측정 시각). 3주차 집계의 유예 시간을 정하는 근거
 * <li>roadstream_gps_batch_size: 요청당 레코드 수
 * <li>roadstream_kafka_publish_seconds: 배치를 Kafka 에 넣고 저장 확인까지 걸린 시간
 * </ul>
 */
@Component
public class IngestMetrics {

	private final MeterRegistry registry;
	private final Counter received;
	private final Counter accepted;
	private final Map<RejectReason, Counter> rejected = new ConcurrentHashMap<>();
	private final Counter dlqFailed;
	private final DistributionSummary arrivalDelay;
	private final DistributionSummary batchSize;
	private final Timer publish;

	public IngestMetrics(MeterRegistry registry) {
		this.registry = registry;
		this.received = Counter.builder("roadstream.gps.received").description("받은 GPS 레코드 수").register(registry);
		this.accepted = Counter.builder("roadstream.gps.accepted").description("검증을 통과해 Kafka 에 저장된 레코드 수").register(registry);
		this.dlqFailed = Counter.builder("roadstream.gps.dlq.failed").description("DLQ 전송 실패 수").register(registry);
		this.arrivalDelay = DistributionSummary.builder("roadstream.gps.arrival.delay")
				.baseUnit("ms").description("수신 시각 - 측정 시각")
				.publishPercentiles(0.5, 0.9, 0.99).publishPercentileHistogram()
				.register(registry);
		this.batchSize = DistributionSummary.builder("roadstream.gps.batch.size")
				.description("요청당 레코드 수").publishPercentiles(0.5, 0.99).register(registry);
		this.publish = Timer.builder("roadstream.kafka.publish")
				.description("배치를 Kafka 에 넣고 저장 확인까지 걸린 시간")
				.publishPercentiles(0.5, 0.9, 0.99).publishPercentileHistogram()
				.register(registry);
	}

	public void batch(int size) {
		batchSize.record(size);
		received.increment(size);
	}

	public void accepted(int count) {
		accepted.increment(count);
	}

	public void rejected(RejectReason reason) {
		rejected.computeIfAbsent(reason, r -> Counter.builder("roadstream.gps.rejected")
				.description("거부한 레코드 수").tag("reason", r.name()).register(registry)).increment();
	}

	public void arrivalDelay(long delayMs) {
		arrivalDelay.record(Math.max(0, delayMs)); // 단말 시계가 약간 빠르면 음수가 될 수 있어 0 으로 자른다
	}

	public void publishDuration(long nanos) {
		publish.record(nanos, TimeUnit.NANOSECONDS);
	}

	public void dlqFailed(int count) {
		dlqFailed.increment(count);
	}
}
