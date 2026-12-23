package io.roadstream.api.speed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisConnectionFailureException;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/** 언제 새 구간으로 넘어가고, Redis 가 멈추면 무엇을 주는지. 시계와 Redis 를 흉내 내므로 Docker 가 필요 없다. */
class LatestSpeedCacheTest {

	static final Instant W0 = Instant.parse("2026-12-23T00:00:00Z");
	static final Instant W1 = W0.plus(SpeedWindow.SIZE);
	static final Instant W2 = W1.plus(SpeedWindow.SIZE);

	final Map<Instant, Integer> redis = new HashMap<>(); // 구간마다 값이 있는 링크 수
	double speedKmh = 40;
	boolean redisDown;
	Instant now;

	final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
	final LatestSpeedCache cache = new LatestSpeedCache(new FakeReader(), new JsonMapper(), () -> now, metrics);

	@Test
	void newWindowIsServed70SecondsAfterItEnds() {
		serve(W0);
		redis.put(W1, 706);
		run(W1, 1, 69);
		assertServed(W0, 706);
		run(W1, 70, 70);
		assertServed(W1, 706);
	}

	@Test
	void waitsUntilEveryPartitionHasPublished() {
		serve(W0);
		run(W1, 1, 100); // 집계가 멈춰 있다
		redis.put(W1, 366); // 되살아난 집계가 파티션 몇 개를 먼저 공개했다
		run(W1, 101, 104);
		redis.put(W1, 706);
		run(W1, 105, 109);
		assertServed(W0, 706);
		run(W1, 110, 110);
		assertServed(W1, 706);
	}

	@Test
	void skipsBacklogWindowsThatAreStillFilling() {
		serve(W0);
		run(W2, 1, 100); // 집계가 5분 넘게 멈춰 있다
		redis.putAll(Map.of(W1, 366, W2, 366)); // 밀린 구간 둘을 함께 공개하는 중이다
		run(W2, 101, 102);
		assertServed(W0, 706);
		redis.putAll(Map.of(W1, 706, W2, 706));
		run(W2, 103, 107);
		assertServed(W0, 706);
		run(W2, 108, 108);
		assertServed(W2, 706);
	}

	@Test
	void doesNotWaitForeverWhenLateLinksKeepComing() {
		serve(W0);
		for (int second = 65; second < 85; second++) {
			redis.put(W1, 500 + second / 4); // 4초마다 하나씩 는다
			run(W1, second, second);
			assertServed(W0, 706);
		}
		run(W1, 85, 85);
		assertServed(W1, 521);
	}

	@Test
	void firstWindowEverIsAlsoWatched() {
		run(W0, 1, 60);
		assertThat(cache.latest().speeds()).isSameAs(LatestSpeeds.NONE);
		assertThat(gauge("window.end")).isZero(); // 비워 두지 않고 0 이어야 "값이 오래됨" 경보가 울린다

		redis.put(W0, 366);
		run(W0, 65, 66);
		redis.put(W0, 706);
		run(W0, 67, 71);
		assertThat(cache.latest().speeds()).isSameAs(LatestSpeeds.NONE);
		run(W0, 72, 72);
		assertServed(W0, 706);
	}

	@Test
	void correctedValuesAreServedAtOnce() {
		serve(W0);
		LatestSpeedCache.Prepared first = cache.latest();
		run(W0, 101, 101);
		assertThat(cache.latest()).isSameAs(first); // 바뀐 것이 없으면 다시 만들지 않는다

		speedKmh = 41; // 늦게 온 점을 더해 고쳤다
		run(W0, 102, 102);
		assertThat(cache.latest().speeds().links()).allMatch(link -> link.speedKmh() == 41);
		assertThat(cache.latest().etag()).isNotEqualTo(first.etag());
	}

	@Test
	void keepsServingWhileRedisIsDown() {
		serve(W0);
		assertThat(gauge("redis.up")).isOne();

		redisDown = true;
		redis.put(W1, 706);
		run(W0, 101, 3664);
		assertServed(W0, 706);
		assertThat(gauge("redis.up")).isZero(); // 응답은 멀쩡하므로 이 지표로만 알 수 있다
		run(W0, 3665, 3665); // 한 시간이 지난 값은 최신이라고 하지 않는다
		assertThat(cache.latest().speeds()).isSameAs(LatestSpeeds.NONE);

		redisDown = false;
		run(W0, 3666, 3666);
		assertThat(gauge("redis.up")).isOne();
	}

	@Test
	void failsOnlyUntilTheFirstRead() {
		redis.put(W0, 706);
		redisDown = true;
		run(W0, 100, 100);
		assertThatThrownBy(cache::latest).isInstanceOf(DataAccessException.class);

		redisDown = false;
		run(W0, 101, 101);
		assertServed(W0, 706); // 대신 줄 앞 구간이 없으므로 지켜보지 않고 바로 준다
	}

	@Test
	void doesNotGoBackWhenRedisLosesItsData() {
		redis.put(W0, 706);
		serve(W1);
		redis.remove(W1);
		run(W1, 101, 120);
		assertServed(W1, 706);
	}

	/** 이 구간을 내주고 있는 데서 시작한다. */
	private void serve(Instant window) {
		redis.put(window, 706);
		run(window, 100, 100);
		assertServed(window, 706);
	}

	/** 구간이 끝나고 from 초 뒤부터 to 초 뒤까지 1초마다 읽는다. */
	private void run(Instant window, int from, int to) {
		for (int second = from; second <= to; second++) {
			now = window.plus(SpeedWindow.SIZE).plusSeconds(second);
			cache.refresh();
		}
	}

	private void assertServed(Instant window, int links) {
		assertThat(cache.latest().speeds().windowStart().toInstant()).isEqualTo(window);
		assertThat(cache.latest().speeds().links()).hasSize(links);
		assertThat(gauge("window.end")).isEqualTo(window.plus(SpeedWindow.SIZE).getEpochSecond());
		assertThat(gauge("window.links")).isEqualTo(links);
	}

	private double gauge(String name) {
		return metrics.get("roadstream.api." + name).gauge().value();
	}

	private class FakeReader extends LatestSpeedReader {

		FakeReader() {
			super(null, null);
		}

		@Override
		LatestSpeeds read(Instant windowStart) {
			if (redisDown) {
				throw new RedisConnectionFailureException("멈춤");
			}
			List<LatestSpeeds.LinkSpeed> links = IntStream.range(0, redis.getOrDefault(windowStart, 0))
					.mapToObj(i -> new LatestSpeeds.LinkSpeed("L" + i, speedKmh, CongestionLevel.SMOOTH, 3, 50)).toList();
			return new LatestSpeeds(SpeedWindow.inSeoul(windowStart), SpeedWindow.inSeoul(windowStart.plus(SpeedWindow.SIZE)), links);
		}
	}
}
