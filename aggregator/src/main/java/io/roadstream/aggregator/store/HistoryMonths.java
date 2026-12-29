package io.roadstream.aggregator.store;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.roadstream.aggregator.config.AggregatorProperties;
import io.roadstream.aggregator.metrics.HistoryMetrics;
import io.roadstream.aggregator.stream.LinkSpeed;

/**
 * 이력 표를 이루는 달마다의 표를 미리 만들고, 보존 기간이 지난 달은 버린다. SQL 은 infra/db/link_speed.sql 의 함수에 있다.
 *
 * <p>표가 없는 달의 값은 저장할 수 없고, 저장에 실패하면 끝없이 다시 쓰므로 뒤의 값까지 모두 막힌다. 그래서 두 번 챙긴다.
 * 평소에는 한 달 앞서 만들어 두고({@link #maintain}), 그래도 없으면 쓰기 직전에 만든다({@link #writable}).
 */
@Component
class HistoryMonths {

	private static final Logger log = LoggerFactory.getLogger(HistoryMonths.class);

	/** 달은 한국 시각으로 나눈다. 서머타임이 없어 언제나 +09:00 이다. */
	private static final ZoneOffset KOREA = ZoneOffset.ofHours(9);

	private final JdbcTemplate jdbc;
	private final Clock clock;
	private final HistoryMetrics metrics;
	private final int keepMonths;

	/** 표가 있는 것을 확인한 달. 쓸 때마다 DB 에 묻지 않으려고 기억한다. */
	private final Set<YearMonth> ready = ConcurrentHashMap.newKeySet();

	HistoryMonths(JdbcTemplate jdbc, Clock clock, HistoryMetrics metrics, AggregatorProperties properties) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.metrics = metrics;
		this.keepMonths = properties.historyMonths();
	}

	static YearMonth monthOf(long epochMs) {
		return YearMonth.from(Instant.ofEpochMilli(epochMs).atOffset(KOREA));
	}

	/**
	 * 저장할 수 있는 값만 골라, 그 달의 표가 있게 해 둔다. 보존 기간이 지난 달이나 다음 달보다 먼 앞날의 값은 뺀다.
	 * 그런 표를 만들면 버린 달이 몇 행만 든 채 되살아나거나, 시각이 틀린 값 하나 때문에 엉뚱한 달이 생긴다.
	 */
	List<LinkSpeed> writable(List<LinkSpeed> speeds) {
		YearMonth thisMonth = monthOf(clock.millis());
		YearMonth oldest = thisMonth.minusMonths(keepMonths - 1);
		YearMonth newest = thisMonth.plusMonths(1);
		List<LinkSpeed> inRange = speeds.stream().filter(speed -> {
			YearMonth month = monthOf(speed.windowStartMs());
			return !month.isBefore(oldest) && !month.isAfter(newest);
		}).toList();
		int skipped = speeds.size() - inRange.size();
		if (skipped > 0) {
			metrics.skipped(skipped);
			log.warn("{} 부터 {} 까지의 값만 저장한다. 벗어난 {}개를 건너뛴다", oldest, newest, skipped);
		}
		inRange.stream().map(speed -> monthOf(speed.windowStartMs())).distinct().forEach(this::ensure);
		return inRange;
	}

	/** 쓰기에 실패했으면 표가 없어진 것일 수도 있다. 다음에는 다시 확인한다. */
	void forget() {
		ready.clear();
	}

	/** 시작할 때와 한 시간마다. 할 일이 없으면 짧은 질의 몇 번으로 끝난다. */
	@Scheduled(fixedDelayString = "PT1H")
	void maintain() {
		try {
			YearMonth thisMonth = monthOf(clock.millis());
			ready.clear(); // 기억이 아니라 실제로 있는지 본다
			ensure(thisMonth);
			ensure(thisMonth.plusMonths(1));
			metrics.readyUntil(thisMonth.plusMonths(2).atDay(1).atStartOfDay().toEpochSecond(KOREA));
		} catch (DataAccessException e) {
			log.warn("이번 달과 다음 달의 이력 표를 확인하지 못했다. 한 시간 뒤에 다시 한다", e);
		}
		try {
			String dropped;
			while ((dropped = jdbc.queryForObject("SELECT drop_oldest_expired_link_speed_month(?)", String.class, keepMonths)) != null) {
				log.info("보존 기간({}달)이 지난 이력 표를 지웠다: {}", keepMonths, dropped);
			}
			metrics.expired(0);
		} catch (DataAccessException e) {
			log.warn("보존 기간이 지난 이력 표를 지우지 못했다. 한 시간 뒤에 다시 한다", e);
			countExpired();
		}
	}

	private void countExpired() {
		try {
			metrics.expired(jdbc.queryForObject("SELECT count(*) FROM expired_link_speed_months(?)", Integer.class, keepMonths));
		} catch (DataAccessException e) {
			log.debug("DB 가 멈춰 지울 달을 세지 못했다", e); // 저장이 밀리는 것으로 드러난다
		}
	}

	private void ensure(YearMonth month) {
		if (ready.contains(month)) {
			return;
		}
		Timestamp start = Timestamp.from(month.atDay(1).atStartOfDay().toInstant(KOREA));
		if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT ensure_link_speed_month(?)", Boolean.class, start))) {
			log.info("{} 의 이력 표를 만들었다", month);
		}
		ready.add(month);
	}
}
