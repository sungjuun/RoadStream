package io.roadstream.api.speed;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.roadstream.api.link.LinkCatalog;
import tools.jackson.databind.json.JsonMapper;

/** Redis 에서 한 구간의 모든 링크를 읽는다. 저장 형식은 집계의 LatestSpeedStore 가 정한다. */
@Component
class LatestSpeedReader {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final StringRedisTemplate redis;
	private final LinkCatalog links;

	LatestSpeedReader(StringRedisTemplate redis, LinkCatalog links) {
		this.redis = redis;
		this.links = links;
	}

	/** 공개된 값이 없는 구간이면 목록이 비어 있다. */
	LatestSpeeds read(Instant windowStart) {
		Map<String, String> values = redis.<String, String>opsForHash().entries("speed:5m:" + windowStart.toEpochMilli());
		List<LatestSpeeds.LinkSpeed> speeds = new ArrayList<>(values.size());
		values.forEach((linkId, message) -> links.roadType(linkId).ifPresent(road -> { // 도로망에서 빠진 링크는 건너뛴다
			Stored stored = JSON.readValue(message, Stored.class);
			speeds.add(new LatestSpeeds.LinkSpeed(linkId, stored.speedKmh(), CongestionLevel.of(road, stored.speedKmh()),
					stored.vehicleCount(), stored.pointCount()));
		}));
		// Redis 는 순서를 정해 주지 않는다. 순서까지 같아야 내용이 같을 때 표식(ETag)도 같다
		speeds.sort(Comparator.comparing(LatestSpeeds.LinkSpeed::linkId));
		return new LatestSpeeds(SpeedWindow.inSeoul(windowStart), SpeedWindow.inSeoul(windowStart.plus(SpeedWindow.SIZE)), speeds);
	}

	/** 저장된 메시지(link.speed.5m.v1)에서 쓰는 값만 읽는다. */
	@JsonIgnoreProperties(ignoreUnknown = true)
	private record Stored(
			@JsonProperty("speed_kmh") double speedKmh,
			@JsonProperty("vehicle_count") int vehicleCount,
			@JsonProperty("point_count") int pointCount) {
	}
}
