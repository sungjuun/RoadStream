package io.roadstream.aggregator.stream;

import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.speed.SpeedTotal;

/**
 * link.speed.5m.v1 의 메시지 값: 링크 하나의 5분 대표속도. 키는 link_id 다.
 *
 * <p>같은 링크와 구간의 값이 다시 나오면 고친 값이다. 이 구간이나 앞 구간에 늦은 점이 더해진 때다. 바뀐 만큼이 아니라 전체 값이므로,
 * 받는 쪽은 (link_id, window_start_ms) 로 찾아 덮어쓰면 된다. 두 번 받아도 결과가 같다.
 *
 * @param windowStartMs 구간이 시작한 시각. 레코드 타임스탬프와 같다. 구간은 5분이다
 * @param speedKmh      대표속도 (0.1km/h 단위). 점이 적으면 신호에 서 있던 시간을 앞 30분에서 빌려 낸 값이다 (SpeedEstimator)
 * @param vehicleCount  이 구간에 지나간 차량 수. 빌려 온 앞 구간의 차는 세지 않는다. 1~2대면 실제와 많이 다를 수 있다
 * @param pointCount    이 구간의 점 수. 늦은 점이 더해질수록 커지고, 앞 구간 때문에 고친 값이면 그대로다
 * @param publishedTsMs 공개한 시각
 */
public record LinkSpeed(
		@JsonProperty("schema_version") int schemaVersion,
		@JsonProperty("link_id") String linkId,
		@JsonProperty("window_start_ms") long windowStartMs,
		@JsonProperty("speed_kmh") double speedKmh,
		@JsonProperty("vehicle_count") int vehicleCount,
		@JsonProperty("point_count") int pointCount,
		@JsonProperty("published_ts_ms") long publishedTsMs) {

	static final int SCHEMA_VERSION = 1;

	public LinkSpeed {
		Objects.requireNonNull(linkId, "link_id 가 없다"); // JSON 을 읽을 때도 거친다
	}

	static LinkSpeed of(LinkWindow window, SpeedTotal total, double speedKmh, long publishedTsMs) {
		return new LinkSpeed(SCHEMA_VERSION, window.linkId(), window.startMs(), speedKmh, total.vehicles(), total.points(), publishedTsMs);
	}
}
