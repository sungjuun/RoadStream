package io.roadstream.aggregator.store;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.stream.LinkSpeed;
import tools.jackson.databind.json.JsonMapper;

/**
 * 최신 대표속도 (Redis). 지도가 자주 읽는 값이라 메모리에 둔다.
 *
 * <p>5분 구간마다 해시 하나에 모든 링크를 담는다: {@code speed:5m:{구간 시작 ms}} → {link_id: 메시지 JSON}.
 * 지도는 언제나 한 구간의 모든 링크를 함께 읽으므로, 링크마다 키를 두는 것보다 한 번에 가져오기 쉽다.
 */
@Component
public class LatestSpeedStore {

	private static final String KEY = "speed:5m:";
	private static final Duration KEEP = Duration.ofHours(1);
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final StringRedisTemplate redis;

	LatestSpeedStore(StringRedisTemplate redis) {
		this.redis = redis;
	}

	public void write(List<LinkSpeed> speeds) {
		Map<Long, Map<String, String>> byWindow = new HashMap<>();
		for (LinkSpeed speed : speeds) {
			byWindow.computeIfAbsent(speed.windowStartMs(), start -> new HashMap<>())
					.put(speed.linkId(), JSON.writeValueAsString(speed)); // 같은 링크가 또 있으면 뒤의 것이 고친 값이다
		}
		byWindow.forEach((start, values) -> {
			redis.opsForHash().putAll(KEY + start, values);
			// 쓴 시각이 아니라 구간 시각을 기준으로 지운다. 밀린 값을 뒤늦게 써도 오래된 구간이 남지 않는다
			redis.expireAt(KEY + start, Instant.ofEpochMilli(start + LinkWindow.SIZE_MS).plus(KEEP));
		});
	}
}
