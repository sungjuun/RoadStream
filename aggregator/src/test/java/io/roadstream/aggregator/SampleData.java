package io.roadstream.aggregator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import io.roadstream.aggregator.eval.MatchedPoint;
import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.speed.SpeedEstimator;
import io.roadstream.aggregator.speed.SpeedTotal;

/** 저장소에 들어 있는 작은 표본(src/test/resources/sample)의 매칭 결과. 여러 테스트가 함께 쓰도록 한 번만 읽는다. */
public final class SampleData {

	/** 맵매칭이 확정한 순서. 늦게 온 점은 뒤쪽에 끼어 있다. */
	public static final List<MatchedPoint> POINTS;

	static {
		try {
			POINTS = MatchedPoint.read(Path.of("src/test/resources/sample/matched.jsonl"));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private SampleData() {
	}

	/** 링크×구간마다 나와야 하는 값 "속도 차량수 점수". 정확도를 잰 코드로 점을 모두 모아 한 번에 낸 것이다. */
	public static Map<LinkWindow, String> expected(List<MatchedPoint> points, double probeShare) {
		Map<LinkWindow, SpeedTotal> totals = MatchedPoint.byWindow(points).entrySet().stream()
				.collect(Collectors.toMap(Map.Entry::getKey, entry -> MatchedPoint.total(entry.getValue())));
		SpeedEstimator estimator = new SpeedEstimator(probeShare);
		return totals.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, entry ->
				estimator.speedKmh(entry.getKey(), totals::get) + " " + entry.getValue().vehicles() + " " + entry.getValue().points()));
	}

	/** 맵매칭이 만드는 형식 그대로 (ADR 0017). */
	public static String json(MatchedPoint p) {
		return String.format(Locale.ROOT, "{\"schema_version\":1,\"vehicle_id\":\"%s\",\"event_ts_ms\":%d,\"link_id\":\"%s\","
				+ "\"offset_m\":%s,\"distance_m\":1.4,\"speed_kmh\":%s,\"late\":false,\"matched_ts_ms\":%d}",
				p.vehicleId(), p.tsMs(), p.linkId(), p.offsetM(), p.speedKmh(), p.matchedTsMs());
	}
}
