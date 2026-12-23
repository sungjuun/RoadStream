package io.roadstream.api.speed;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.roadstream.api.link.LinkCatalog;
import tools.jackson.databind.json.JsonMapper;

/** Redis 에서 가장 최근에 공개된 구간을 읽는다. 저장 형식은 집계의 LatestSpeedStore 가 정한다. */
@Component
class LatestSpeedReader {

	/**
	 * 구간이 끝나고 이만큼 지나야 최신으로 본다. 집계는 60초 뒤부터 몇 초에 걸쳐 파티션마다 따로 공개하므로,
	 * 바로 읽으면 일부 링크만 있는 구간이 보여 지도가 비었다가 채워진다.
	 */
	static final Duration SETTLED = Duration.ofSeconds(70);

	/** Redis 에 남아 있는 구간 수 (1시간). */
	private static final int KEPT_WINDOWS = 12;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final StringRedisTemplate redis;
	private final LinkCatalog links;
	private final Clock clock;

	LatestSpeedReader(StringRedisTemplate redis, LinkCatalog links, Clock clock) {
		this.redis = redis;
		this.links = links;
		this.clock = clock;
	}

	/** 최신 구간이 비어 있으면(집계가 밀리거나 멈춤) 남아 있는 것 중 가장 최근 구간을 돌려준다. */
	LatestSpeeds read() {
		Instant start = SpeedWindow.lastEndedBy(clock.instant().minus(SETTLED));
		for (int i = 0; i < KEPT_WINDOWS; i++, start = start.minus(SpeedWindow.SIZE)) {
			Map<String, String> values = redis.<String, String>opsForHash().entries("speed:5m:" + start.toEpochMilli());
			if (!values.isEmpty()) {
				return new LatestSpeeds(SpeedWindow.inSeoul(start), SpeedWindow.inSeoul(start.plus(SpeedWindow.SIZE)), toLinks(values));
			}
		}
		return new LatestSpeeds(null, null, List.of());
	}

	private List<LatestSpeeds.LinkSpeed> toLinks(Map<String, String> values) {
		List<LatestSpeeds.LinkSpeed> speeds = new ArrayList<>(values.size());
		values.forEach((linkId, message) -> links.roadType(linkId).ifPresent(road -> { // 도로망에서 빠진 링크는 건너뛴다
			Stored stored = JSON.readValue(message, Stored.class);
			speeds.add(new LatestSpeeds.LinkSpeed(linkId, stored.speedKmh(), CongestionLevel.of(road, stored.speedKmh()),
					stored.vehicleCount(), stored.pointCount()));
		}));
		return speeds;
	}

	/** 저장된 메시지(link.speed.5m.v1)에서 쓰는 값만 읽는다. */
	@JsonIgnoreProperties(ignoreUnknown = true)
	private record Stored(
			@JsonProperty("speed_kmh") double speedKmh,
			@JsonProperty("vehicle_count") int vehicleCount,
			@JsonProperty("point_count") int pointCount) {
	}
}
