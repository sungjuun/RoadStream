package io.roadstream.aggregator.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.speed.SpeedTotal;

/**
 * 맵매칭 결과 파일(matched.jsonl)의 한 점. 형식은 gps.matched.v1 과 같다.
 *
 * @param matchedTsMs 확정한 시각(서버 시계). 구간이 끝난 뒤 얼마나 기다려야 하는지 따질 때 쓴다
 */
public record MatchedPoint(String vehicleId, long tsMs, String linkId, double offsetM, double speedKmh, long matchedTsMs) {

	public static List<MatchedPoint> read(Path file) throws IOException {
		List<MatchedPoint> points = new ArrayList<>();
		// intern: 같은 ID 가 수백만 번 나온다. 하나만 남기고 함께 쓴다
		JsonLines.forEach(file, row -> points.add(new MatchedPoint(row.get("vehicle_id").asString().intern(), row.get("event_ts_ms").asLong(),
				row.get("link_id").asString().intern(), row.get("offset_m").asDouble(), row.get("speed_kmh").asDouble(),
				row.get("matched_ts_ms").asLong())));
		return points;
	}

	/** 링크별 5분 구간으로 모은다. 한 구간 안에서는 같은 차량끼리 시간 순서로 놓인다. */
	public static Map<LinkWindow, List<MatchedPoint>> byWindow(List<MatchedPoint> points) {
		return points.stream()
				.sorted(Comparator.comparing(MatchedPoint::vehicleId).thenComparingLong(MatchedPoint::tsMs))
				.collect(Collectors.groupingBy(MatchedPoint::window));
	}

	MatchedPoint onLink(String otherLinkId) {
		return new MatchedPoint(vehicleId, tsMs, otherLinkId, offsetM, speedKmh, matchedTsMs);
	}

	/** 한 구간의 점을 운영과 같은 코드로 합한다. */
	public static SpeedTotal total(List<MatchedPoint> points) {
		SpeedTotal total = new SpeedTotal();
		points.forEach(p -> total.add(p.vehicleId(), p.speedKmh()));
		return total;
	}

	LinkWindow window() {
		return LinkWindow.at(linkId, tsMs);
	}
}
