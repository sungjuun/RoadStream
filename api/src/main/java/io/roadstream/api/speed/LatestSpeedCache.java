package io.roadstream.api.speed;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.OffsetDateTime;
import java.util.zip.GZIPOutputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * 가장 최근 구간의 응답을 미리 만들어 둔다 (ADR 0025). 1초마다 Redis 에서 읽어 내용이 바뀌었을 때만 다시 만들고, 요청에는 만들어 둔
 * 것을 그대로 보낸다. 요청이 아무리 많아도 Redis 는 1초에 한 번만 읽고, Redis 가 멈춰도 마지막 값을 계속 준다.
 *
 * <p>지표는 /actuator/prometheus 로 노출된다. 앞 단계가 어디서 막혀도 결국 내주는 구간이 오래되므로, 값이 제때 나오는지는 첫 지표
 * 하나로 안다.
 * <ul>
 * <li>roadstream_api_window_end_seconds: 내주는 구간이 끝난 시각(초). 내줄 구간이 없으면 0
 * <li>roadstream_api_window_links: 그 구간에서 값이 있는 링크 수
 * <li>roadstream_api_redis_up: Redis 에서 읽고 있으면 1, 읽지 못해 마지막 값을 주고 있으면 0
 * </ul>
 */
@Component
class LatestSpeedCache {

	private static final Logger log = LoggerFactory.getLogger(LatestSpeedCache.class);

	/** 끝난 지 이만큼 지난 구간부터 본다. 집계는 60초 뒤부터 파티션마다 5초 간격으로 확인해 공개하므로, 65초면 거의 다 들어온 뒤다. */
	private static final Duration PUBLISHED = Duration.ofSeconds(65);

	/**
	 * 새 구간의 링크가 이 동안 늘지 않으면 다 모인 것으로 보고 넘어간다. 집계가 뒤늦게 되살아나 밀린 구간을 공개할 때는 65초가 이미
	 * 지났으므로, 지켜보지 않으면 일부 링크만 담긴 구간이 나간다. 길이는 집계가 파티션마다 확인하는 간격과 같다.
	 */
	private static final Duration UNCHANGED = Duration.ofSeconds(5);

	/** 늘고 있어도 이만큼 지켜봤으면 넘어간다. 늦게 온 점 때문에 링크가 하나씩 계속 늘 수도 있다. */
	private static final Duration MAX_WATCH = Duration.ofSeconds(20);

	/** Redis 에 남아 있는 구간 수 (1시간). 더 오래된 값은 최신이라고 하지 않는다. */
	private static final int KEPT_WINDOWS = 12;

	/** 보낼 준비를 마친 응답. etag 는 내용이 바뀌면 달라지는 표식이다. */
	record Prepared(LatestSpeeds speeds, byte[] json, byte[] gzip, String etag) {
	}

	private final LatestSpeedReader reader;
	private final JsonMapper mapper;
	private final InstantSource clock;

	private volatile Prepared prepared; // 시작한 뒤로 아직 읽지 못했으면 null
	private volatile int failures; // 이어서 읽지 못한 횟수
	private Watch watch; // 넘어가려고 지켜보는 새 구간. 없으면 null

	LatestSpeedCache(LatestSpeedReader reader, JsonMapper mapper, InstantSource clock, MeterRegistry registry) {
		this.reader = reader;
		this.mapper = mapper;
		this.clock = clock;
		Gauge.builder("roadstream.api.window.end", this::windowEndSeconds)
				.baseUnit("seconds").description("내주는 구간이 끝난 시각").register(registry);
		Gauge.builder("roadstream.api.window.links", () -> served().links().size())
				.description("내주는 구간에서 값이 있는 링크 수").register(registry);
		// 마지막 값을 계속 주므로 응답만 봐서는 Redis 가 멈춘 것을 알 수 없다. 그래서 따로 알린다
		Gauge.builder("roadstream.api.redis.up", () -> prepared != null && failures == 0 ? 1 : 0)
				.description("Redis 에서 읽고 있는가").register(registry);
	}

	/** 요청에 보낼 응답. */
	Prepared latest() {
		Prepared latest = prepared;
		if (latest == null) {
			throw new DataAccessResourceFailureException("시작한 뒤로 아직 Redis 에서 읽지 못했다");
		}
		return latest;
	}

	@Scheduled(fixedDelayString = "${roadstream.api.refresh-interval}")
	void refresh() {
		Instant now = clock.instant();
		Instant newest = SpeedWindow.lastEndedBy(now.minus(PUBLISHED));
		Instant expired = newest.minus(SpeedWindow.SIZE.multipliedBy(KEPT_WINDOWS));
		LatestSpeeds next = served().startsAfter(expired) ? served() : LatestSpeeds.NONE;
		try {
			next = choose(next, newest, expired, now);
			if (failures > 0) {
				log.info("Redis 에서 다시 읽는다 ({}번 실패한 뒤)", failures);
				failures = 0;
			}
		} catch (DataAccessException e) {
			if (failures++ == 0) {
				log.warn("Redis 에서 읽지 못했다. 다시 읽을 때까지 마지막 값을 준다", e);
			}
			if (prepared == null) {
				return; // 줄 값이 없다. 빈 목록은 "지나간 차가 없다"는 뜻이 되므로, 읽을 때까지 503 을 준다
			}
		}
		if (prepared == null || !next.equals(prepared.speeds())) {
			prepared = prepare(next);
		}
	}

	/** 내주던 구간보다 새것이 다 모였으면 그것을, 아니면 내주던 구간을 고른다. 더 오래된 구간으로 돌아가지는 않는다. */
	private LatestSpeeds choose(LatestSpeeds current, Instant newest, Instant expired, Instant now) {
		boolean serving = current != LatestSpeeds.NONE;
		Instant currentStart = serving ? current.windowStart().toInstant() : expired;
		LatestSpeeds next = newestBetween(currentStart, newest);
		if (next == LatestSpeeds.NONE) {
			watch = null;
		} else {
			watch = watch == null ? new Watch(next, now, now) : watch.see(next, now);
			if (prepared == null || watch.isComplete(now)) { // 막 시작했으면 대신 줄 구간이 없으므로 지켜보지 않는다
				return next;
			}
		}
		if (!serving) {
			return LatestSpeeds.NONE;
		}
		LatestSpeeds corrected = reader.read(currentStart); // 늦은 점으로 고친 값을 반영한다
		return corrected.links().isEmpty() ? current : corrected; // Redis 가 값을 잃었어도 내주던 것은 계속 준다
	}

	/** after 보다 뒤에 시작한 구간 가운데 값이 있는 가장 최근 구간. */
	private LatestSpeeds newestBetween(Instant after, Instant newest) {
		for (Instant start = newest; start.isAfter(after); start = start.minus(SpeedWindow.SIZE)) {
			LatestSpeeds speeds = reader.read(start);
			if (!speeds.links().isEmpty()) {
				return speeds;
			}
		}
		return LatestSpeeds.NONE;
	}

	private LatestSpeeds served() {
		Prepared latest = prepared;
		return latest == null ? LatestSpeeds.NONE : latest.speeds();
	}

	/** 없을 때 비워 두면(NaN) 크기를 비교하는 경보가 언제나 거짓이 되어 울리지 않는다. 0 이면 아주 오래된 값으로 읽힌다. */
	private double windowEndSeconds() {
		OffsetDateTime end = served().windowEnd();
		return end == null ? 0 : end.toEpochSecond();
	}

	private Prepared prepare(LatestSpeeds speeds) {
		byte[] json = mapper.writeValueAsBytes(speeds);
		// 압축한 것과 안 한 것에 같은 표식을 쓰므로, 바이트까지 같다는 뜻의 강한 태그가 아니라 약한 태그(W/)를 쓴다
		return new Prepared(speeds, json, gzip(json), "W/\"" + DigestUtils.md5DigestAsHex(json) + "\"");
	}

	private static byte[] gzip(byte[] content) {
		ByteArrayOutputStream compressed = new ByteArrayOutputStream();
		try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
			gzip.write(content);
		} catch (IOException e) {
			throw new UncheckedIOException(e); // 메모리에 쓰므로 일어나지 않는다
		}
		return compressed.toByteArray();
	}

	/**
	 * 새 구간에 링크가 다 모였는지 지켜본 기록.
	 *
	 * @param since   처음 본 시각
	 * @param grownAt 링크가 마지막으로 늘어난 시각
	 */
	private record Watch(LatestSpeeds seen, Instant since, Instant grownAt) {

		Watch see(LatestSpeeds next, Instant now) {
			if (!next.windowStart().equals(seen.windowStart())) {
				return new Watch(next, now, now); // 그 사이 더 새로운 구간이 나왔다
			}
			return new Watch(next, since, next.links().size() > seen.links().size() ? now : grownAt);
		}

		boolean isComplete(Instant now) {
			return !now.isBefore(grownAt.plus(UNCHANGED)) || !now.isBefore(since.plus(MAX_WATCH));
		}
	}
}
