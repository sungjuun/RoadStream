package io.roadstream.api.access;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 이용자마다 토큰 버킷을 하나씩 두고 센다. API 의 메모리에 두므로 다시 띄우면 처음부터 세고, 여러 대로 늘리면 대마다 따로 센다.
 * 요청마다 Redis 에 물으면 처리량이 절반으로 줄고, Redis 가 멈출 때 API 도 함께 멈춘다 (ADR 0035).
 */
final class RateLimiter {

	/** 막힌 이용자를 셀 때 보는 기간. 이보다 오래 쓰지 않은 통은 버린다. */
	private static final long REMEMBERED = TimeUnit.MINUTES.toNanos(1);

	private final Limit limit;
	private final int maxClients;
	private final LongSupplier nanoTime;
	private final long keptIdle;
	private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

	/** 기억할 수 있는 수를 넘어 새로 온 이용자가 함께 쓰는 통. 주소를 바꿔 가며 불러도 메모리가 끝없이 늘지 않는다. */
	private final TokenBucket shared;

	RateLimiter(Limit limit, int maxClients, LongSupplier nanoTime) {
		this.limit = limit;
		this.maxClients = maxClients;
		this.nanoTime = nanoTime;
		// 통이 가득 찬 뒤에만 버려야 한다. 덜 찬 통을 버리면 새로 만들 때 가득 차 있어 한도보다 많이 지나간다
		this.keptIdle = Math.max(REMEMBERED, (long) Math.ceil(limit.burst() / limit.perSecond() * TimeUnit.SECONDS.toNanos(1)));
		this.shared = new TokenBucket(limit, nanoTime.getAsLong());
	}

	/** 불러도 되면 0, 안 되면 몇 초 뒤에 다시 부르면 되는지. */
	long secondsToWait(String client) {
		long now = nanoTime.getAsLong();
		long nanos = bucketOf(client, now).take(limit, now);
		return (nanos + TimeUnit.SECONDS.toNanos(1) - 1) / TimeUnit.SECONDS.toNanos(1); // 올림. 버리면 너무 일찍 다시 온다
	}

	private TokenBucket bucketOf(String client, long now) {
		TokenBucket bucket = buckets.get(client);
		if (bucket != null) {
			return bucket;
		}
		if (buckets.size() >= maxClients) {
			return shared;
		}
		return buckets.computeIfAbsent(client, c -> new TokenBucket(limit, now));
	}

	/** 오래 오지 않은 이용자를 잊는다. */
	void forgetIdle() {
		long now = nanoTime.getAsLong();
		buckets.values().removeIf(bucket -> bucket.idleFor(keptIdle, now));
	}

	/** 최근 1분 동안 한 번이라도 막힌 이용자의 수. */
	long recentlyRefused() {
		long now = nanoTime.getAsLong();
		return buckets.values().stream().filter(bucket -> bucket.refusedWithin(REMEMBERED, now)).count();
	}

	int clients() {
		return buckets.size();
	}
}
