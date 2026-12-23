package io.roadstream.api.speed;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * 지금 어느 구간을 내주는지 2초마다 확인해 지표로 낸다. /actuator/prometheus 로 노출된다.
 * 앞 단계가 어디서 막혀도 결국 이 값이 오래되므로, 값이 제때 나오는지를 이것 하나로 안다.
 *
 * <ul>
 * <li>roadstream_api_window_end_seconds: 내주는 구간이 끝난 시각(초). 내줄 구간이 없으면 0
 * <li>roadstream_api_window_links: 그 구간에서 값이 있는 링크 수
 * </ul>
 */
@Component
class LatestWindowMonitor {

	private final LatestSpeedReader reader;
	private volatile LatestSpeeds latest = new LatestSpeeds(null, null, List.of());

	LatestWindowMonitor(LatestSpeedReader reader, MeterRegistry registry) {
		this.reader = reader;
		// 없을 때 비워 두면(NaN) 크기를 비교하는 경보가 언제나 거짓이 되어 울리지 않는다. 0 이면 아주 오래된 값으로 읽힌다
		Gauge.builder("roadstream.api.window.end", () -> latest.windowEnd() == null ? 0 : latest.windowEnd().toEpochSecond())
				.baseUnit("seconds").description("내주는 구간이 끝난 시각").register(registry);
		Gauge.builder("roadstream.api.window.links", () -> latest.links().size())
				.description("내주는 구간에서 값이 있는 링크 수").register(registry);
	}

	@Scheduled(fixedDelay = 2, timeUnit = TimeUnit.SECONDS)
	void check() {
		try {
			latest = reader.read();
		} catch (DataAccessException e) {
			// Redis 에서 읽지 못하는 동안은 전의 값을 둔다. 시간이 지나면 오래된 값이 되어 드러난다
		}
	}
}
