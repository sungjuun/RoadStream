package io.roadstream.api.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** 가짜 시계로 통이 차고 비는 양을 확인한다. */
class RateLimiterTest {

	private static final Limit FIVE_A_SECOND = new Limit(5, 50);

	private final AtomicLong now = new AtomicLong(Long.MAX_VALUE - 1_000); // nanoTime 은 아무 값에서나 시작하고, 넘치면 음수가 된다
	private final RateLimiter limiter = new RateLimiter(FIVE_A_SECOND, 3, now::get);

	@Test
	void burstPassesThenOnlyTheRefillDoes() {
		assertThat(allowed("a", 100)).isEqualTo(50);
		pass(Duration.ofSeconds(2));
		assertThat(allowed("a", 100)).isEqualTo(10);
		pass(Duration.ofHours(1)); // 오래 쉬어도 통보다 많이 차지는 않는다
		assertThat(allowed("a", 100)).isEqualTo(50);
	}

	@Test
	void steadyCallsNeverExceedTheRateOverAnyBoundary() {
		allowed("a", 50);
		int passed = 0;
		for (int i = 0; i < 1_000; i++) { // 10초 동안 초당 100번
			pass(Duration.ofMillis(10));
			passed += allowed("a", 1);
		}
		assertThat(passed).isBetween(49, 50);
	}

	@Test
	void refusedCallerWhoWaitsAsToldIsAllowed() {
		RateLimiter slow = new RateLimiter(new Limit(0.4, 1), 3, now::get); // 2.5초에 한 번
		assertThat(slow.secondsToWait("a")).isZero();
		assertThat(slow.secondsToWait("a")).isEqualTo(3); // 2.5초를 올린 값. 2 라고 하면 돌아왔을 때 또 막힌다
		pass(Duration.ofSeconds(2));
		assertThat(slow.secondsToWait("a")).isEqualTo(1);
		pass(Duration.ofSeconds(1));
		assertThat(slow.secondsToWait("a")).isZero();
	}

	@Test
	void clientsDoNotAffectEachOther() {
		allowed("a", 100);
		assertThat(allowed("b", 100)).isEqualTo(50);
	}

	@Test
	void threadsTogetherGetNoMoreThanTheLimit() throws Exception {
		AtomicInteger passed = new AtomicInteger();
		var threads = Executors.newFixedThreadPool(8);
		for (int i = 0; i < 8; i++) {
			threads.submit(() -> passed.addAndGet(allowed("a", 1_000)));
		}
		threads.shutdown();
		assertThat(threads.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
		assertThat(passed).hasValue(50);
	}

	@Test
	void newClientsShareOneBucketWhenMemoryIsFull() {
		allowed("a", 1);
		allowed("b", 1);
		allowed("c", 1);
		assertThat(allowed("d", 30) + allowed("e", 30)).isEqualTo(50);
		assertThat(limiter.clients()).isEqualTo(3);
		assertThat(allowed("a", 100)).isEqualTo(49); // 먼저 온 이용자는 그대로다
	}

	@Test
	void onlyLongIdleClientsAreForgotten() {
		allowed("idle", 100);
		pass(Duration.ofSeconds(50));
		allowed("busy", 100);
		pass(Duration.ofSeconds(11));
		limiter.forgetIdle();
		assertThat(limiter.clients()).isEqualTo(1);
		assertThat(allowed("busy", 100)).isEqualTo(50);

		RateLimiter slow = new RateLimiter(new Limit(0.1, 60), 3, now::get); // 다 차는 데 10분
		for (int i = 0; i < 60; i++) {
			slow.secondsToWait("a");
		}
		pass(Duration.ofMinutes(2));
		slow.forgetIdle();
		assertThat(slow.clients()).as("덜 찬 통을 버리면 다시 올 때 가득 차 있다").isEqualTo(1);
	}

	@Test
	void refusedClientsAreCountedForAMinute() {
		allowed("a", 51);
		allowed("b", 51);
		allowed("c", 50);
		assertThat(limiter.recentlyRefused()).isEqualTo(2);
		pass(Duration.ofSeconds(61));
		assertThat(limiter.recentlyRefused()).isZero();
	}

	@Test
	void limitThatBlocksEveryoneIsRejected() {
		assertThatThrownBy(() -> new Limit(0, 50)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new Limit(5, 0)).isInstanceOf(IllegalArgumentException.class);
	}

	private void pass(Duration time) {
		now.addAndGet(time.toNanos());
	}

	private int allowed(String client, int calls) {
		int passed = 0;
		for (int i = 0; i < calls; i++) {
			if (limiter.secondsToWait(client) == 0) {
				passed++;
			}
		}
		return passed;
	}
}
