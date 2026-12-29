package io.roadstream.api.access;

import java.util.concurrent.TimeUnit;

/**
 * 토큰 버킷: 이용자마다 하나씩 두는 동전 통. 요청마다 동전을 하나 꺼내고, 통은 정해진 속도로 다시 찬다.
 *
 * <p>통이 가득 차 있으면 burst 번까지 한꺼번에 받아 주지만, 길게는 초당 perSecond 번을 넘지 못한다. "1초에 몇 번"으로 끊어 세면
 * 앞 1초의 끝과 뒤 1초의 처음에 몰아 보내 한도의 두 배까지 지나갈 수 있는데, 이 방식에는 그런 경계가 없다.
 *
 * <p>시간마다 채우는 일을 따로 돌리지 않는다. 꺼낼 때 지난번부터 흐른 시간만큼 찼다고 계산한다.
 */
final class TokenBucket {

	private static final double NANOS_PER_SECOND = TimeUnit.SECONDS.toNanos(1);

	private double tokens;
	private long usedAt;
	private long refusedAt;
	private boolean refused;

	TokenBucket(Limit limit, long now) {
		this.tokens = limit.burst();
		this.usedAt = now;
	}

	/** 동전을 하나 꺼낸다. 꺼냈으면 0, 비었으면 하나가 찰 때까지 남은 시간(나노초). */
	synchronized long take(Limit limit, long now) {
		if (now - usedAt > 0) { // 여러 스레드가 함께 부르면 더 이른 시각이 늦게 올 수 있다. 그때는 흐른 시간이 없는 것으로 본다
			tokens = Math.min(limit.burst(), tokens + (now - usedAt) / NANOS_PER_SECOND * limit.perSecond());
			usedAt = now;
		}
		if (tokens >= 1) {
			tokens--;
			return 0;
		}
		refused = true;
		refusedAt = now;
		return (long) Math.ceil((1 - tokens) / limit.perSecond() * NANOS_PER_SECOND);
	}

	synchronized boolean idleFor(long nanos, long now) {
		return now - usedAt > nanos;
	}

	synchronized boolean refusedWithin(long nanos, long now) {
		return refused && now - refusedAt <= nanos;
	}
}
