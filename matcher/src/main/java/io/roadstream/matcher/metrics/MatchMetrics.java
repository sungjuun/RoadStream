package io.roadstream.matcher.metrics;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.roadstream.matcher.hmm.MatchEvent;

/**
 * 맵매칭 지표. /actuator/prometheus 로 노출된다.
 *
 * <ul>
 * <li>roadstream_match_received_total: 받은 점
 * <li>roadstream_match_matched_total{late}: 링크를 확정해 내보낸 점
 * <li>roadstream_match_events_total{event}: 중복, 너무 늦음, 후보 없음, 새 궤적 시작 횟수
 * <li>roadstream_match_delay_ms: 측정부터 확정까지 걸린 시간
 * <li>roadstream_match_distance_m: GPS 점과 확정한 링크 사이 거리. 정답이 없는 운영 환경에서 매칭 품질을 짐작하는 지표다
 * <li>roadstream_match_vehicles: 상태를 들고 있는 차량 수
 * </ul>
 */
@Component
public class MatchMetrics {

	private final Counter received;
	private final Counter matchedOnTime;
	private final Counter matchedLate;
	private final Map<MatchEvent, Counter> events = new EnumMap<>(MatchEvent.class);
	private final DistributionSummary delay;
	private final DistributionSummary distance;
	private final AtomicInteger vehicles = new AtomicInteger();

	public MatchMetrics(MeterRegistry registry) {
		this.received = Counter.builder("roadstream.match.received").description("받은 GPS 점 수").register(registry);
		this.matchedOnTime = matched(registry, false);
		this.matchedLate = matched(registry, true);
		for (MatchEvent event : MatchEvent.values()) {
			events.put(event, Counter.builder("roadstream.match.events").description("매칭 중 생긴 일의 횟수")
					.tag("event", event.name()).register(registry));
		}
		this.delay = DistributionSummary.builder("roadstream.match.delay").baseUnit("ms")
				.description("측정 시각부터 링크 확정까지 걸린 시간").publishPercentiles(0.5, 0.99).register(registry);
		this.distance = DistributionSummary.builder("roadstream.match.distance").baseUnit("m")
				.description("GPS 점과 확정한 링크 사이 거리").publishPercentiles(0.5, 0.95).register(registry);
		registry.gauge("roadstream.match.vehicles", vehicles);
	}

	private static Counter matched(MeterRegistry registry, boolean late) {
		return Counter.builder("roadstream.match.matched").description("링크를 확정한 점 수")
				.tag("late", String.valueOf(late)).register(registry);
	}

	public void received() {
		received.increment();
	}

	public void matched(boolean late, long delayMs, double distanceM) {
		(late ? matchedLate : matchedOnTime).increment();
		delay.record(Math.max(0, delayMs));
		distance.record(distanceM);
	}

	public void event(MatchEvent event) {
		events.get(event).increment();
	}

	public void vehiclesChanged(int difference) {
		vehicles.addAndGet(difference);
	}
}
